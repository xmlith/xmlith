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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.jaxp.Canaries.b;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;

class JdkXsltTest {
    static final JdkProvider JDK = JdkProvider.create(ProviderPolicy.secureDefaults());
    static final String XSL = "<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='1.0'>";
    static final String SHEET = XSL + "<xsl:output method='xml' omit-xml-declaration='yes'/>"
            + "<xsl:param name='label' select=\"'none'\"/><xsl:param name='factor' select='1'/><xsl:param name='on' select='false()'/>"
            + "<xsl:template match='/r'><out label='{$label}' on='{$on}'><xsl:for-each select='v'>"
            + "<x><xsl:value-of select='. * $factor'/></x></xsl:for-each><xsl:message>seen <xsl:value-of select='count(v)'/></xsl:message>"
            + "</out></xsl:template></xsl:stylesheet>";
    static final String INPUT = "<r><v>1</v><v>2.5</v></r>";

    static CompiledStylesheet sheet(String s) {
        return JDK.compileStylesheet(XmlSource.bytes(b(s)));
    }

    static String run(CompiledStylesheet s, String input, Params p) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.transform(JDK.load(XmlSource.bytes(b(input))), p, OutputTarget.stream(out));
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void typedParametersMessagesAndStreamOutput() {
        CompiledStylesheet s = sheet(SHEET);
        assertEquals("<out label=\"none\" on=\"false\"><x>1</x><x>2.5</x></out>", run(s, INPUT, Params.none()));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformResult r = s.transform(JDK.load(XmlSource.bytes(b(INPUT))),
                Params.none().with("label", "L").with("factor", 2L).with("on", true), OutputTarget.stream(out));
        assertEquals("<out label=\"L\" on=\"true\"><x>2</x><x>5</x></out>", out.toString(StandardCharsets.UTF_8));
        assertEquals(out.size(), r.bytesWritten());
        assertNull(r.published());
        assertEquals(List.of("seen 2"), r.messages());
        assertEquals(1, r.messageCount());
        assertEquals("<out label=\"none\" on=\"false\"><x>0.5</x><x>1.25</x></out>",
                run(s, INPUT, Params.none().with("factor", 0.5)));
    }

    @Test
    void compiledStylesheetIsReusableAndThreadSafe() throws Exception {
        CompiledStylesheet s = sheet(SHEET);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> fs = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                final long f = i;
                fs.add(pool.submit(() -> run(s, INPUT, Params.none().with("factor", f)).equals(
                        "<out label=\"none\" on=\"false\"><x>" + f + "</x><x>" + fmt(2.5 * f) + "</x></out>")));
            }
            for (Future<Boolean> f : fs) {
                assertTrue(f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    static String fmt(double d) {
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }

    @Test
    void staticAndDynamicErrors() {
        assertEquals(ProviderErrorCode.XSLT_INVALID, assertThrows(ProviderException.class,
                () -> sheet(XSL + "<xsl:template match='/'><xsl:value-of select='1+'/></xsl:template></xsl:stylesheet>")).code());
        assertEquals(ProviderErrorCode.XSLT_INVALID, assertThrows(ProviderException.class,
                () -> sheet(XSL + "<xsl:nosuch/></xsl:stylesheet>")).code());
        assertEquals(ProviderErrorCode.STYLESHEET_REJECTED, assertThrows(ProviderException.class,
                () -> sheet(XSL + "<xsl:template>")).code());
        CompiledStylesheet terminate = sheet(XSL + "<xsl:template match='/'>partial<xsl:message terminate='yes'>stop"
                + "</xsl:message></xsl:template></xsl:stylesheet>");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ProviderException e = assertThrows(ProviderException.class,
                () -> terminate.transform(JDK.load(XmlSource.bytes(b(INPUT))), Params.none(), OutputTarget.stream(out)));
        assertEquals(ProviderErrorCode.XSLT_DYNAMIC, e.code());
        assertEquals(0, out.size(), "nothing reaches a stream target unless the transformation succeeds");
    }

    @Test
    void fileTargetIsStagedAndPublishedAtomically(@TempDir Path dir) throws IOException {
        CompiledStylesheet s = sheet(SHEET);
        ProviderDocument in = JDK.load(XmlSource.bytes(b(INPUT)));
        Path out = dir.resolve("out.xml");
        TransformResult r = s.transform(in, Params.none(), OutputTarget.file(out));
        assertEquals(out, r.published());
        assertEquals("<out label=\"none\" on=\"false\"><x>1</x><x>2.5</x></out>", Files.readString(out));
        assertEquals(Files.size(out), r.bytesWritten());
        // no-clobber by default
        assertEquals(ProviderErrorCode.OUTPUT_EXISTS, assertThrows(ProviderException.class,
                () -> s.transform(in, Params.none(), OutputTarget.file(out))).code());
        // replace on request
        s.transform(in, Params.none().with("label", "2"), OutputTarget.file(out, true));
        assertTrue(Files.readString(out).contains("label=\"2\""));
        // failure leaves the previous file untouched and no staging file behind
        byte[] before = Files.readAllBytes(out);
        CompiledStylesheet failing = sheet(XSL + "<xsl:template match='/'>x<xsl:message terminate='yes'/></xsl:template>"
                + "</xsl:stylesheet>");
        assertEquals(ProviderErrorCode.XSLT_DYNAMIC, assertThrows(ProviderException.class,
                () -> failing.transform(in, Params.none(), OutputTarget.file(out, true))).code());
        assertArrayEquals(before, Files.readAllBytes(out));
        assertNoStaging(dir);
    }

    static void assertNoStaging(Path dir) throws IOException {
        try (Stream<Path> l = Files.list(dir)) {
            assertEquals(List.of(), l.filter(p -> p.getFileName().toString().endsWith(".staging")).toList());
        }
    }

    @Test
    void unsafeOutputDestinationsAreRejected(@TempDir Path dir) throws IOException {
        CompiledStylesheet s = sheet(SHEET);
        ProviderDocument in = JDK.load(XmlSource.bytes(b(INPUT)));
        assertEquals(ProviderErrorCode.OUTPUT_REJECTED, assertThrows(ProviderException.class,
                () -> s.transform(in, Params.none(), OutputTarget.file(dir, true))).code(), "directory");
        assertEquals(ProviderErrorCode.OUTPUT_REJECTED, assertThrows(ProviderException.class,
                () -> s.transform(in, Params.none(), OutputTarget.file(dir.resolve("missing/out.xml"), true))).code(),
                "missing parent is never created");
        assertFalse(Files.exists(dir.resolve("missing")));
        Path victim = dir.resolve("victim.txt");
        Files.writeString(victim, "keep");
        Path link = dir.resolve("link.xml");
        Files.createSymbolicLink(link, victim);
        assertEquals(ProviderErrorCode.OUTPUT_REJECTED, assertThrows(ProviderException.class,
                () -> s.transform(in, Params.none(), OutputTarget.file(link, true))).code(), "symbolic link");
        assertEquals("keep", Files.readString(victim));
        assertNoStaging(dir);
    }

    @Test
    void outputIsBounded(@TempDir Path dir) throws IOException {
        String big = XSL + "<xsl:output method='text'/><xsl:template match='/'><xsl:for-each select='//v'>"
                + "0123456789</xsl:for-each></xsl:template></xsl:stylesheet>";
        String input = "<r>" + "<v/>".repeat(20) + "</r>";
        JdkProvider exact = JdkProvider.create(ProviderPolicy.builder().maxOutputBytes(200).build());
        ByteArrayOutputStream ok = new ByteArrayOutputStream();
        exact.compileStylesheet(XmlSource.bytes(b(big))).transform(exact.load(XmlSource.bytes(b(input))), Params.none(),
                OutputTarget.stream(ok));
        assertEquals(200, ok.size());
        JdkProvider p = JdkProvider.create(ProviderPolicy.builder().maxOutputBytes(199).build());
        CompiledStylesheet s = p.compileStylesheet(XmlSource.bytes(b(big)));
        ProviderDocument in = p.load(XmlSource.bytes(b(input)));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(ProviderErrorCode.OUTPUT_LIMIT, assertThrows(ProviderException.class,
                () -> s.transform(in, Params.none(), OutputTarget.stream(out))).code());
        assertEquals(0, out.size());
        Path f = dir.resolve("big.txt");
        assertEquals(ProviderErrorCode.OUTPUT_LIMIT, assertThrows(ProviderException.class,
                () -> s.transform(in, Params.none(), OutputTarget.file(f))).code());
        assertFalse(Files.exists(f));
        assertNoStaging(dir);
    }

    @Test
    void failingCallerStreamIsReported() {
        OutputStream broken = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("disk full");
            }
        };
        assertEquals(ProviderErrorCode.OUTPUT_FAILED, assertThrows(ProviderException.class,
                () -> sheet(SHEET).transform(JDK.load(XmlSource.bytes(b(INPUT))), Params.none(), OutputTarget.stream(broken))).code());
    }

    @Test
    void identityTransformAtNativeMaximumDepth() {
        String identity = XSL + "<xsl:output omit-xml-declaration='yes'/><xsl:template match='@*|node()'><xsl:copy>"
                + "<xsl:apply-templates select='@*|node()'/></xsl:copy></xsl:template></xsl:stylesheet>";
        int depth = XmlLimits.secureDefaults().maxDepth();
        String deep = "<e>".repeat(depth) + "</e>".repeat(depth);
        assertEquals(deep.replace("<e></e>", "<e/>"), run(sheet(identity), deep, Params.none()));
    }

    @Test
    void stylesheetLimits() {
        JdkProvider bytes = JdkProvider.create(ProviderPolicy.builder().maxStylesheetBytes(100).build());
        ProviderException e = assertThrows(ProviderException.class, () -> bytes.compileStylesheet(XmlSource.bytes(b(SHEET))));
        assertEquals(ProviderErrorCode.STYLESHEET_LIMIT, e.code());
        JdkProvider nodes = JdkProvider.create(ProviderPolicy.builder().maxNodes(10).build());
        assertEquals(ProviderErrorCode.STYLESHEET_LIMIT, assertThrows(ProviderException.class,
                () -> nodes.compileStylesheet(XmlSource.bytes(b(SHEET)))).code());
    }
}
