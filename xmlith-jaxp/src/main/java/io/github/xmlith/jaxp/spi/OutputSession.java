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
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;

/**
 * One staged, bounded output of a transformation. The provider writes to {@link #stream()}; {@link #commit()}
 * publishes after success; {@link #abort()} discards on failure (idempotent). Publication semantics follow the
 * pipeline's STAGED mode: a stream target receives nothing before commit, a file target is published
 * atomically or not at all and a pre-existing file is untouched on failure.
 */
public final class OutputSession implements AutoCloseable {
    /** Thrown inside the provider's write path when the bound is exceeded. */
    public static final class LimitExceeded extends IOException {
        private static final long serialVersionUID = 1L;

        LimitExceeded(long max) {
            super("output exceeds maxOutputBytes " + max);
        }
    }

    private final OutputTarget target;
    private final long max;
    private final String provider;
    private final Bounded stream;
    private Path tmp;
    private FileChannel channel;
    private byte[] buf;
    private int len;
    private boolean done;

    private OutputSession(OutputTarget target, long max, String provider) {
        this.target = target;
        this.max = max;
        this.provider = provider;
        this.stream = new Bounded();
    }

    /** Validates the target and opens the staging area. */
    public static OutputSession open(OutputTarget target, long maxBytes, String provider) {
        boolean memory = target instanceof OutputTarget.Stream;
        // in-memory staging is bounded by array capacity as well
        OutputSession s = new OutputSession(target, memory ? Math.min(maxBytes, Integer.MAX_VALUE - 16) : maxBytes, provider);
        if (memory) {
            s.buf = new byte[(int) Math.min(8192, Math.max(16, maxBytes))];
        } else {
            s.openFile((OutputTarget.File) target);
        }
        return s;
    }

    private void openFile(OutputTarget.File f) {
        Path target = f.path().toAbsolutePath().normalize();
        Path dir = target.getParent();
        if (dir == null || !Files.isDirectory(dir)) {
            throw new ProviderException(ProviderErrorCode.OUTPUT_REJECTED, provider,
                    "output directory does not exist (directories are never created)");
        }
        if (Files.isSymbolicLink(target)) {
            throw new ProviderException(ProviderErrorCode.OUTPUT_REJECTED, provider, "output target is a symbolic link");
        }
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new ProviderException(ProviderErrorCode.OUTPUT_REJECTED, provider, "output target is a directory");
        }
        if (!f.replaceExisting() && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new ProviderException(ProviderErrorCode.OUTPUT_EXISTS, provider, "output target exists (no-clobber)");
        }
        try {
            FileAttribute<?>[] attrs = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                    ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                    : new FileAttribute<?>[0];
            tmp = Files.createTempFile(dir, "." + target.getFileName() + ".", ".staging", attrs);
            channel = FileChannel.open(tmp, StandardOpenOption.WRITE);
        } catch (IOException e) {
            abort();
            throw new ProviderException(ProviderErrorCode.OUTPUT_FAILED, provider, "cannot create a staging file beside the target",
                    null, e);
        }
    }

    /** The bounded stream the provider writes to. */
    public OutputStream stream() {
        return stream;
    }

    /** True once a write exceeded the bound (the provider saw {@link LimitExceeded}). */
    public boolean limitExceeded() {
        return stream.exceeded;
    }

    public long bytes() {
        return stream.count;
    }

    /** Publishes the staged output; returns the published file, or null for a stream target. */
    public Path commit() {
        if (done) {
            throw new IllegalStateException("output session already finished");
        }
        if (stream.exceeded) {
            abort();
            throw new ProviderException(ProviderErrorCode.OUTPUT_LIMIT, provider, "output exceeds maxOutputBytes " + max);
        }
        done = true;
        if (target instanceof OutputTarget.Stream s) {
            try {
                s.out().write(buf, 0, len);
                s.out().flush();
            } catch (IOException e) {
                throw new ProviderException(ProviderErrorCode.OUTPUT_FAILED, provider,
                        "copy to the caller stream failed (a stream cannot roll back; it may hold partial output)", null, e);
            } finally {
                buf = null;
            }
            return null;
        }
        OutputTarget.File f = (OutputTarget.File) target;
        Path dest = f.path().toAbsolutePath().normalize();
        try {
            if (stream.file != null) {
                stream.file.flush();
            }
            channel.force(true);
            channel.close();
        } catch (IOException e) {
            cleanup();
            throw new ProviderException(ProviderErrorCode.OUTPUT_FAILED, provider, "cannot flush the staging file", null, e);
        }
        try {
            if (f.replaceExisting()) {
                if (Files.isSymbolicLink(dest) || Files.isDirectory(dest, LinkOption.NOFOLLOW_LINKS)) {
                    throw new ProviderException(ProviderErrorCode.OUTPUT_REJECTED, provider,
                            "output target became a symbolic link or directory");
                }
                Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.createLink(dest, tmp);
                try {
                    Files.deleteIfExists(tmp); // the target is published; the staging name is only a second link
                } catch (IOException ignored) {
                    // best effort: a leftover .staging link does not change the published content
                }
            }
            tmp = null;
            return dest;
        } catch (FileAlreadyExistsException e) {
            cleanup();
            throw new ProviderException(ProviderErrorCode.OUTPUT_EXISTS, provider, "output target appeared during the run", null, e);
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
            cleanup();
            throw new ProviderException(ProviderErrorCode.OUTPUT_FAILED, provider,
                    "the file system cannot publish atomically (no non-atomic fallback)", null, e);
        } catch (IOException e) {
            cleanup();
            throw new ProviderException(ProviderErrorCode.OUTPUT_FAILED, provider, "cannot publish the output", null, e);
        } catch (ProviderException e) {
            cleanup();
            throw e;
        }
    }

    /** Discards staged output (idempotent). */
    public void abort() {
        done = true;
        buf = null;
        cleanup();
    }

    private void cleanup() {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
        if (tmp != null) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort; reported staging files carry the .staging suffix
            }
            tmp = null;
        }
    }

    @Override
    public void close() {
        if (!done) {
            abort();
        }
    }

    private final class Bounded extends OutputStream {
        long count;
        boolean exceeded;
        private OutputStream file;

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int n) throws IOException {
            if (done) {
                throw new IOException("output session finished");
            }
            if (exceeded || count + n > max) {
                exceeded = true;
                throw new LimitExceeded(max);
            }
            if (buf != null) {
                if (len + n > buf.length) {
                    buf = Arrays.copyOf(buf, (int) Math.min(max, Math.max((long) buf.length * 2, (long) len + n)));
                }
                System.arraycopy(b, off, buf, len, n);
                len += n;
            } else {
                if (file == null) {
                    file = new java.io.BufferedOutputStream(Channels.newOutputStream(channel), 65_536);
                }
                file.write(b, off, n);
            }
            count += n;
        }
    }
}
