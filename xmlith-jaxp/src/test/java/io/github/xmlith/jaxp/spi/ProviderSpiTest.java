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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.core.internal.XmlChars;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderPolicy;

/** The bridge's XML character/name rules equal the kernel's; bounded, identity-checked module acquisition. */
class ProviderSpiTest {
    @Test
    void xmlTextEqualsTheKernelRulesForEveryCodePoint() {
        for (int c = 0; c <= 0x10FFFF; c++) {
            if (XmlText.isChar(c) != XmlChars.isChar(c) || XmlText.isNameStart(c) != XmlChars.isNameStartNoColon(c)
                    || XmlText.isNameChar(c) != XmlChars.isNameCharNoColon(c)) {
                throw new AssertionError("differs from the kernel at U+" + Integer.toHexString(c));
            }
        }
        for (String s : new String[] {"a", "_a.b-c", "ªa", "a:b", "1a", "À·", "", "a\uD800", "😀"}) {
            assertEquals(XmlChars.isNCName(s), XmlText.isNcName(s), s);
        }
    }

    @Test
    void firstInvalidAndTruncate() {
        assertEquals(-1, XmlText.firstInvalid("a😀\t\n\r�"));
        assertEquals(1, XmlText.firstInvalid("a\uD83D"));
        assertEquals(0, XmlText.firstInvalid("\uDE00\uD83D"));
        assertEquals(1, XmlText.firstInvalid("a\u0000"));
        assertEquals(0, XmlText.firstInvalid("￾"));
        assertEquals("ab", XmlText.truncate("ab😀", 3));
        assertEquals("ab😀", XmlText.truncate("ab😀c", 4));
        assertEquals("abc", XmlText.truncate("abc", 9));
    }

    static ModuleAccess access(Path root, long max, Consumer<Path> beforeOpen) {
        return new ModuleAccess(ProviderPolicy.builder().stylesheetModules(root).maxStylesheetBytes(max).build(), beforeOpen);
    }

    static Path root(Path tmp) throws Exception {
        Path r = Files.createDirectory(tmp.resolve("root"));
        Files.setPosixFilePermissions(r, PosixFilePermissions.fromString("rwxr-xr-x")); // umask independent
        return r.toRealPath();
    }

    @Test
    void acquisitionIsBoundedWhileReading(@TempDir Path tmp) throws Exception {
        Path root = root(tmp);
        Files.writeString(root.resolve("m.xsl"), "<x/>");
        Denials d = new Denials();
        // the file grows past maxStylesheetBytes after the size check: the read loop stops at max + 1
        ModuleAccess grow = access(root, 64, p -> {
            try {
                Files.write(p, new byte[10_000], StandardOpenOption.APPEND);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        assertNull(grow.acquire("m.xsl", null, d));
        assertEquals(ProviderErrorCode.STYLESHEET_LIMIT, d.first());
        Files.writeString(root.resolve("m.xsl"), "<x/>"); // the grown file is refused by the size check up front
        ModuleAccess.Module m = access(root, 64, p -> { }).acquire("m.xsl", null, new Denials());
        assertNotNull(m);
        assertArrayEquals("<x/>".getBytes(StandardCharsets.UTF_8), m.bytes());
    }

    @Test
    void aModuleChangedOrSwappedBetweenCheckAndReadIsRefused(@TempDir Path tmp) throws Exception {
        Path root = root(tmp);
        Path outside = Files.writeString(Files.createDirectory(tmp.resolve("outside")).resolve("evil.xsl"), "<evil/>");
        Files.writeString(root.resolve("m.xsl"), "<a/>");
        // same size, new content and time: identity check refuses
        Denials d1 = new Denials();
        assertNull(access(root, 1024, p -> {
            try {
                Files.writeString(p, "<b/>");
                Files.setLastModifiedTime(p, FileTime.fromMillis(Files.getLastModifiedTime(p).toMillis() + 5_000));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).acquire("m.xsl", null, d1));
        assertEquals(ProviderErrorCode.RESOLUTION_DENIED, d1.first());
        // replaced by a symbolic link to a file outside the root: the final component is not followed
        Files.writeString(root.resolve("n.xsl"), "<a/>");
        Denials d2 = new Denials();
        assertNull(access(root, 1024, p -> {
            try {
                Files.delete(p);
                Files.createSymbolicLink(p, outside);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).acquire("n.xsl", null, d2));
        assertEquals(ProviderErrorCode.RESOLUTION_DENIED, d2.first());
    }

    @Test
    void untrustedDirectoriesAreRefusedAtPolicyAndAtResolution(@TempDir Path tmp) throws Exception {
        Path root = root(tmp);
        Path sub = Files.createDirectory(root.resolve("sub"));
        Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.writeString(sub.resolve("m.xsl"), "<x/>");
        ModuleAccess a = access(root, 1024, p -> { });
        Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("rwxrwxr-x")); // group-writable (umask 002)
        Denials d = new Denials();
        assertNull(a.acquire("sub/m.xsl", null, d));
        assertEquals(ProviderErrorCode.RESOLUTION_DENIED, d.first());
        Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("rwxr-xr-x"));
        assertNotNull(access(root, 1024, p -> { }).acquire("sub/m.xsl", null, new Denials()));
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwxrwx---"));
        assertThrows(IllegalArgumentException.class, () -> ProviderPolicy.builder().stylesheetModules(root));
        assertNull(ModuleAccess.untrusted(sub));
    }
}
