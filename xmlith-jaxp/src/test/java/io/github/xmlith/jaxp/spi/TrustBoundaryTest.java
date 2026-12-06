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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderPolicy;

/**
 * (Trust boundary): stylesheet-module acquisition is deny-by-default and bounded, and the approved root's
 * ancestors are checked too (a writable ancestor could swap the whole root). Sticky ancestors such as /tmp are accepted.
 */
class TrustBoundaryTest {
    private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    private static void chmod(Path p, String mode) throws Exception {
        assertEquals(0, new ProcessBuilder("chmod", mode, p.toString()).inheritIO().start().waitFor());
    }

    private static Path tree(Path tmp, String ancestorMode) throws Exception {
        Path anc = Files.createDirectory(tmp.resolve("anc"));
        Path root = Files.createDirectory(anc.resolve("root"));
        chmod(anc, "755");
        chmod(root, "755");
        Files.writeString(root.resolve("m.xsl"), "<x/>");
        chmod(anc, ancestorMode);
        return root;
    }

    @Test
    void withoutAnApprovedRootEveryModuleIsDenied(@TempDir Path tmp) throws Exception {
        Files.writeString(tmp.resolve("m.xsl"), "<x/>");
        ModuleAccess a = new ModuleAccess(ProviderPolicy.builder().build());
        assertFalse(a.enabled());
        for (String href : new String[] {"m.xsl", tmp.resolve("m.xsl").toUri().toString(), "http://example.invalid/m.xsl"}) {
            Denials d = new Denials();
            assertNull(a.acquire(href, null, d));
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, d.first());
        }
    }

    @Test
    void theNumberOfModulesPerCompilationIsBounded(@TempDir Path tmp) throws Exception {
        assumeTrue(POSIX);
        Path root = tree(tmp, "755");
        ModuleAccess a = new ModuleAccess(ProviderPolicy.builder().stylesheetModules(root).maxStylesheetModules(2).build());
        assertNotNull(a.acquire("m.xsl", null, new Denials()));
        assertNotNull(a.acquire("m.xsl", null, new Denials()));
        Denials d = new Denials();
        assertNull(a.acquire("m.xsl", null, d));
        assertEquals(ProviderErrorCode.STYLESHEET_LIMIT, d.first());
    }

    @Test
    void aGroupWritableAncestorIsRefusedAtPolicyAndAtResolution(@TempDir Path tmp) throws Exception {
        assumeTrue(POSIX);
        Path root = tree(tmp, "775");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ProviderPolicy.builder().stylesheetModules(root));
        assertTrue(e.getMessage().contains("ancestor"), e.getMessage());
        chmod(root.getParent(), "755");
        ModuleAccess a = new ModuleAccess(ProviderPolicy.builder().stylesheetModules(root).build());
        assertNotNull(a.acquire("m.xsl", null, new Denials()));
        chmod(root.getParent(), "775"); // after the policy was built: every resolution re-checks
        Denials d = new Denials();
        assertNull(new ModuleAccess(ProviderPolicy.builder().build()).acquire("m.xsl", null, new Denials()));
        assertNull(a.acquire("m.xsl", null, d));
        assertEquals(ProviderErrorCode.RESOLUTION_DENIED, d.first());
        chmod(root.getParent(), "755");
    }

    @Test
    void aWorldWritableAncestorWithoutStickyBitIsRefused(@TempDir Path tmp) throws Exception {
        assumeTrue(POSIX);
        Path root = tree(tmp, "777");
        assertNotNull(ModuleAccess.untrustedAncestor(root.toRealPath()));
        assertThrows(IllegalArgumentException.class, () -> ProviderPolicy.builder().stylesheetModules(root));
        chmod(root.getParent(), "755");
    }

    @Test
    void aStickyAncestorLikeTmpIsAccepted(@TempDir Path tmp) throws Exception {
        assumeTrue(POSIX);
        Path root = tree(tmp, "1777");
        assertEquals("rwxrwxrwx", PosixFilePermissions.toString(Files.getPosixFilePermissions(root.getParent())));
        assertNull(ModuleAccess.untrustedAncestor(root.toRealPath()));
        ModuleAccess a = new ModuleAccess(ProviderPolicy.builder().stylesheetModules(root).build());
        assertNotNull(a.acquire("m.xsl", null, new Denials()));
        chmod(root.getParent(), "755");
    }
}
