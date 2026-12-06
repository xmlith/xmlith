/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * See the NOTICE file distributed with this work for copyright ownership.
 */
package io.github.xmlith.jaxp.spi;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Consumer;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderPolicy;

/**
 * The approved offline resolution policy for stylesheet modules: {@code xsl:import}/{@code xsl:include}
 * of regular files inside {@link ProviderPolicy#stylesheetModuleRoot()} only. A relative href resolves against the
 * including module's {@code file:} system id when that lies inside the root, otherwise against the root itself; an
 * absolute href must be a {@code file:} URI; the real path (symbolic links resolved) must stay inside the root; at most
 * {@code maxStylesheetModules} modules per compilation.
 * <p>
 * Acquisition ({@link #acquire}): every directory from the module up to the root must be trusted
 * ({@link #untrusted}), and so must every ancestor of the root ({@link #untrustedAncestor}: sticky directories such as
 * {@code /tmp} are accepted); the file is opened without following a final symbolic link and read by a loop that stops at
 * {@code maxStylesheetBytes + 1} bytes, so a file that grows after the size check never causes a larger allocation; the
 * file's identity (file key), size and modification time are compared before and after the read and a change refuses the
 * module. The caller parses the returned private copy with the native secure parser and hands the provider only the
 * resulting tree. Not race-free against a writer of the trusted tree (Java has no {@code openat}/{@code fstat}): that is
 * the trust boundary, enforced, not assumed. Not thread-safe (one per compilation).
 */
public final class ModuleAccess {
    /** An acquired module: its real path and a private copy of its bytes (never handed out to a provider). */
    public record Module(Path path, byte[] bytes) {
        public Module {
            Objects.requireNonNull(path, "path");
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Module m && m.path.equals(path) && Arrays.equals(m.bytes, bytes);
        }

        @Override
        public int hashCode() {
            return path.hashCode() * 31 + Arrays.hashCode(bytes);
        }

        @Override
        public String toString() {
            return "Module[" + path.getFileName() + ", " + bytes.length + " bytes]";
        }
    }

    private final ProviderPolicy policy;
    private final Path root;
    private final Consumer<Path> beforeOpen;
    private int resolved;

    public ModuleAccess(ProviderPolicy policy) {
        this(policy, p -> { });
    }

    /** Test seam: {@code beforeOpen} runs between the checks and the open (to swap or grow the file). */
    ModuleAccess(ProviderPolicy policy, Consumer<Path> beforeOpen) {
        this.policy = policy;
        this.root = policy.stylesheetModuleRoot();
        this.beforeOpen = beforeOpen;
    }

    public boolean enabled() {
        return root != null;
    }

    /**
     * Null if {@code dir} is trusted, otherwise the reason. POSIX: owned by the process user or by root, and neither
     * group- nor other-writable. Other file systems: owned by the process user (ACLs are not inspected; such hosts are
     * not verified - Windows is NOT_RUN).
     */
    public static String untrusted(Path dir) {
        try {
            PosixFileAttributes px = null;
            UserPrincipal owner;
            try {
                px = Files.readAttributes(dir, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                owner = px.owner();
            } catch (UnsupportedOperationException e) {
                owner = Files.getFileAttributeView(dir, FileOwnerAttributeView.class, LinkOption.NOFOLLOW_LINKS).getOwner();
            }
            if (!ownedByProcessOrRoot(dir, owner, px != null)) {
                return "owned by another user";
            }
            if (px != null && (px.permissions().contains(PosixFilePermission.GROUP_WRITE)
                    || px.permissions().contains(PosixFilePermission.OTHERS_WRITE))) {
                return "writable by group or others";
            }
            return null;
        } catch (IOException | RuntimeException e) {
            return "ownership cannot be verified";
        }
    }

    /**
     * Null if no ancestor of the approved root (its real path) can be used to swap the root, otherwise the reason.
     * Each ancestor up to the file-system root must be owned by the process user or root and either not writable by
     * group or others, or - like {@code /tmp} - writable by them with the sticky bit set (only an entry's owner or the
     * directory's owner can rename or delete it). An unreadable sticky bit (no {@code unix} attribute view) counts as not
     * set. POSIX file systems only: elsewhere (Windows: NOT_RUN) ancestors are not checked - their owners are system
     * principals and ACLs are not inspected - so the trust of the hierarchy above the root is the deployer's responsibility.
     */
    public static String untrustedAncestor(Path root) {
        if (!root.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return null;
        }
        for (Path a = root.getParent(); a != null; a = a.getParent()) {
            String why = untrusted(a);
            if (why == null) {
                continue;
            }
            if (why.equals("writable by group or others") && sticky(a)) { // ownership was already verified
                continue;
            }
            return "ancestor " + a + " " + why;
        }
        return null;
    }

    private static boolean sticky(Path dir) {
        try {
            Object mode = Files.getAttribute(dir, "unix:mode", LinkOption.NOFOLLOW_LINKS);
            return mode instanceof Integer m && (m & 01000) != 0;
        } catch (IOException | UnsupportedOperationException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Owner check: by numeric uid where the platform exposes it ({@code unix:uid} of the directory against the process's
     * effective uid, so a container user without a passwd entry works), else by the user name of {@code user.name}.
     */
    private static boolean ownedByProcessOrRoot(Path dir, UserPrincipal owner, boolean posix) throws IOException {
        Integer uid = processUid();
        if (uid != null) {
            try {
                Object o = Files.getAttribute(dir, "unix:uid", LinkOption.NOFOLLOW_LINKS);
                if (o instanceof Integer ou) {
                    return ou.intValue() == uid || ou == 0;
                }
            } catch (UnsupportedOperationException | IllegalArgumentException ignored) {
                // no unix attribute view: fall back to names
            }
        }
        var lookup = FileSystems.getDefault().getUserPrincipalLookupService();
        if (owner.equals(lookup.lookupPrincipalByName(System.getProperty("user.name")))) {
            return true;
        }
        if (posix) {
            try {
                return owner.equals(lookup.lookupPrincipalByName("root"));
            } catch (IOException ignored) {
                return false;
            }
        }
        return false;
    }

    /** The process's uid on Unix-like hosts (JDK module {@code jdk.security.auth}), or null where unavailable. */
    private static Integer processUid() {
        try {
            Class<?> c = Class.forName("com.sun.security.auth.module.UnixSystem");
            Object u = c.getConstructor().newInstance();
            return (int) (long) (Long) c.getMethod("getUid").invoke(u);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return null;
        }
    }

    /** The approved file for {@code href} relative to {@code base}; otherwise records a denial in {@code d} and returns null. */
    public Path resolve(String href, String base, Denials d) {
        if (root == null) {
            d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module resolution denied by policy (deny-all)");
            return null;
        }
        if (++resolved > policy.maxStylesheetModules()) {
            d.record(ProviderErrorCode.STYLESHEET_LIMIT, "more than " + policy.maxStylesheetModules() + " stylesheet modules");
            return null;
        }
        Path p;
        try {
            URI h = new URI(href);
            if (h.isAbsolute()) {
                if (!"file".equalsIgnoreCase(h.getScheme())) {
                    d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module outside the approved root (scheme " + h.getScheme() + ")");
                    return null;
                }
                p = Path.of(h);
            } else {
                Path dir = root;
                if (base != null && !base.isEmpty()) {
                    try {
                        URI b = new URI(base);
                        if ("file".equalsIgnoreCase(b.getScheme())) {
                            Path bp = Path.of(b).getParent();
                            Path rb = bp == null ? null : bp.toRealPath(); // real paths: the root is a real path
                            if (rb != null && rb.startsWith(root)) {
                                dir = rb;
                            }
                        }
                    } catch (Exception ignored) {
                        // a non-file or unusable base (the main stylesheet's id): resolve against the root
                    }
                }
                p = dir.resolve(h.getPath()).normalize();
            }
        } catch (Exception e) {
            d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module href is not a valid URI");
            return null;
        }
        try {
            if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
                d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module not found");
                return null;
            }
            Path real = p.toRealPath(); // '..' and symbolic links resolved: the containment check below is on the real path
            if (!real.startsWith(root) || !Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
                d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module escapes the approved root");
                return null;
            }
            for (Path dir = real.getParent(); dir != null && dir.startsWith(root); dir = dir.getParent()) {
                String why = untrusted(dir);
                if (why != null) {
                    d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module directory is not trusted (" + why + ")");
                    return null;
                }
            }
            if (untrustedAncestor(root) != null) { // re-checked per module: permissions may change after the policy was built
                d.record(ProviderErrorCode.RESOLUTION_DENIED, "an ancestor of the stylesheet module root is not trusted");
                return null;
            }
            if (Files.size(real) > policy.maxStylesheetBytes()) {
                d.record(ProviderErrorCode.STYLESHEET_LIMIT, "stylesheet module larger than maxStylesheetBytes");
                return null;
            }
            return real;
        } catch (IOException e) {
            d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module cannot be read");
            return null;
        }
    }

    /**
     * Resolves {@code href} ({@link #resolve}) and reads the module with bounded, identity-checked acquisition; null after
     * recording a denial in {@code d}.
     */
    public Module acquire(String href, String base, Denials d) {
        Path real = resolve(href, base, d);
        if (real == null) {
            return null;
        }
        long max = policy.maxStylesheetBytes();
        try {
            BasicFileAttributes before = Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            beforeOpen.accept(real);
            byte[] buf = new byte[(int) Math.min(Math.max(before.size(), 0) + 1, Math.min(max + 1, 1 << 20))];
            int n = 0;
            try (InputStream in = Files.newInputStream(real, LinkOption.NOFOLLOW_LINKS)) {
                for (;;) {
                    if (n == buf.length) {
                        if (n > max) {
                            d.record(ProviderErrorCode.STYLESHEET_LIMIT, "stylesheet module larger than maxStylesheetBytes");
                            return null;
                        }
                        buf = Arrays.copyOf(buf, (int) Math.min(max + 1, (long) buf.length * 2));
                    }
                    int r = in.read(buf, n, buf.length - n);
                    if (r < 0) {
                        break;
                    }
                    n += r;
                }
            }
            if (n > max) {
                d.record(ProviderErrorCode.STYLESHEET_LIMIT, "stylesheet module larger than maxStylesheetBytes");
                return null;
            }
            BasicFileAttributes after = Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!after.isRegularFile() || !Objects.equals(before.fileKey(), after.fileKey()) || after.size() != n
                    || before.size() != n || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
                d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module changed while it was read");
                return null;
            }
            return new Module(real, n == buf.length ? buf : Arrays.copyOf(buf, n));
        } catch (IOException e) {
            d.record(ProviderErrorCode.RESOLUTION_DENIED, "stylesheet module cannot be read");
            return null;
        }
    }
}
