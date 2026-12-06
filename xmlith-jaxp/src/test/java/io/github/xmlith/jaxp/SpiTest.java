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
package io.github.xmlith.jaxp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.jaxp.Canaries.b;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.spi.Names;
import io.github.xmlith.jaxp.spi.Redaction;
import io.github.xmlith.jaxp.spi.Screens;

class SpiTest {
    @Test
    void redactionRemovesQuotedTextUrisAndPaths() {
        String r = Redaction.redact("Invalid URI 'file:///Users/x/secret.xsl' near /home/u/a/b.xml and C:\\data\\x.xml:\n"
                + "see http://example.com/q \"quoted secret\"");
        assertFalse(r.contains("secret"), r);
        assertFalse(r.contains("/Users"), r);
        assertFalse(r.contains("/home/u"), r);
        assertFalse(r.contains("example.com"), r);
        assertFalse(r.contains("C:\\data"), r);
        assertFalse(r.contains("\n"), r);
        assertTrue(r.startsWith("Invalid URI '…'"), r);
        assertEquals("", Redaction.redact(null));
        assertTrue(Redaction.redact("x".repeat(5000)).length() <= 301);
    }

    @Test
    void nestingIgnoresStringLiterals() {
        assertEquals(0, Screens.nesting("a + b"));
        assertEquals(3, Screens.nesting("f((a[1]))"));
        assertEquals(1, Screens.nesting("f(')))(((', \"[[[[\")"));
        assertEquals(2, Screens.nesting("map{'k': (1)}"));
        assertEquals(1, Screens.nesting(")))(")); // unbalanced closers never go negative
    }

    @Test
    void javaBindingNamespacesAreRecognized() {
        for (String ns : new String[] {"java:java.lang.Runtime", "JAVA:x", "xalan://java.lang.System",
                "http://xml.apache.org/xalan/java", "http://xml.apache.org/xalan/java/java.io.File", "http://xml.apache.org/xslt/java",
                "http://xml.apache.org/xalan/xsltc/java", "http://xml.apache.org/xalan/redirect",
                "org.apache.xalan.xslt.extensions.Redirect", "http://xml.apache.org/xalan/xsltc", "http://saxon.sf.net/java-type"}) {
            assertTrue(Screens.deniedNamespace(ns), ns);
        }
        for (String ns : new String[] {"", "urn:x", "http://exslt.org/common", "http://www.w3.org/1999/XSL/Transform",
                "http://saxon.sf.net/", "http://xml.apache.org/xalan"}) {
            assertFalse(Screens.deniedNamespace(ns), ns);
        }
    }

    @Test
    void names() {
        assertTrue(Names.isNcName("a"));
        assertTrue(Names.isNcName("_a.b-c1"));
        assertTrue(Names.isNcName("é"));
        for (String bad : new String[] {"", "1a", "-a", "a:b", "a b", "a$"}) {
            assertFalse(Names.isNcName(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> Names.requireNcName("p:x", "name"));
    }

    @Test
    void jdkDiagnosticsNeverCarryLocalPaths(@TempDir Path dir) {
        JdkProvider jdk = JdkProvider.create(ProviderPolicy.secureDefaults());
        String local = dir.resolve("sheet.xsl").toUri().toString();
        ProviderException e = assertThrows(ProviderException.class, () -> jdk.compileStylesheet(XmlSource.bytes(b(
                "<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='1.0'><xsl:import href='" + local
                        + "'/></xsl:stylesheet>"))));
        assertFalse(e.getMessage().contains(dir.toString()), e.getMessage());
        assertFalse(e.getMessage().contains(System.getProperty("user.dir")), e.getMessage());
        ProviderException bad = assertThrows(ProviderException.class, () -> jdk.compileStylesheet(XmlSource.bytes(b(
                "<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='1.0'><xsl:template match='/'>"
                        + "<xsl:value-of select=\"'" + dir + "' +\"/></xsl:template></xsl:stylesheet>"))));
        assertEquals(ProviderErrorCode.XSLT_INVALID, bad.code());
        assertFalse(bad.getMessage().contains(dir.toString()), bad.getMessage());
    }
}
