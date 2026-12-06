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
package io.github.xmlith.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.cli.CliTestSupport.ORDERS;
import static io.github.xmlith.cli.CliTestSupport.ORDERS_XSD;
import static io.github.xmlith.cli.CliTestSupport.listing;
import static io.github.xmlith.cli.CliTestSupport.run;
import static io.github.xmlith.cli.CliTestSupport.write;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TransformCommandTest {
    static final String NDJSON = """
            {"id":1,"amount":12.50,"note":"first"}
            {"id":2,"amount":0,"note":"second"}
            {"id":3,"amount":250.00,"note":null}
            """;

    @TempDir
    Path dir;
    String doc;

    @BeforeEach
    void files() throws Exception {
        doc = write(dir, "orders.xml", ORDERS).toString();
    }

    static String[] args(String... extra) {
        List<String> a = new ArrayList<>(List.of("transform", "--record", "/orders/order", "--required", "id:long=@id", "--field",
                "amount:decimal=amount", "--field", "note=note"));
        a.addAll(List.of(extra));
        return a.toArray(String[]::new);
    }

    @Test
    void ndjsonToStdout() {
        CliTestSupport.Result r = run(args("-i", doc)).expect(0);
        assertEquals(NDJSON, r.out());
        assertEquals("", r.err());
    }

    @Test
    void csvJsonAndXmlRecords() {
        assertEquals("id,amount,note\r\n1,12.50,first\r\n2,0,second\r\n3,250.00,\r\n", run(args("-i", doc, "--to", "csv")).expect(0).out());
        assertEquals("id;amount;note\n1;12.50;first\n2;0;second\n3;250.00;\n",
                run(args("-i", doc, "--to", "csv", "--csv-delimiter", ";", "--csv-lf")).expect(0).out());
        String json = run(args("-i", doc, "--to", "json")).expect(0).out();
        assertTrue(json.startsWith("[{\"id\":1,\"amount\":12.50,\"note\":\"first\"}"), json);
        Object parsed = CliTestSupport.MiniJson.parse(json.trim());
        assertEquals(3, ((List<?>) parsed).size());
        String xml = run(args("-i", doc, "--to", "xml", "--xml-root", "out", "--xml-record", "o")).expect(0).out();
        assertTrue(xml.contains("<out><o><id>1</id><amount>12.50</amount><note>first</note></o>"), xml);
        run(args("-i", doc, "--csv-lf")).expect(2); // csv options need --to csv
    }

    @Test
    void filterWithTypedVariable() {
        String out = run(args("-i", doc, "--filter", "amount > $min", "--var", "min:decimal=10")).expect(0).out();
        assertEquals(2, out.split("\n").length);
        assertFalse(out.contains("\"id\":2"));
    }

    @Test
    void fileOutputStagedNoClobberAndOverwrite() throws Exception {
        Path out = dir.resolve("orders.ndjson");
        run(args("-i", doc, "-o", out.toString())).expect(0);
        assertEquals(NDJSON, Files.readString(out));
        Files.writeString(out, "precious");
        assertEquals("OUTPUT_EXISTS", run(args("-i", doc, "-o", out.toString(), "--format", "json")).expect(3).jsonOfType("error").get("code"));
        assertEquals("precious", Files.readString(out));
        run(args("-i", doc, "-o", out.toString(), "--overwrite")).expect(0);
        assertEquals(NDJSON, Files.readString(out));
        assertEquals(List.of("orders.ndjson", "orders.xml"), listing(dir));
        run(args("-o", "-", "--overwrite", "-i", doc)).expect(2); // --overwrite with standard output
        run(args("-i", doc, "-o", dir.resolve("missing-dir").resolve("x.ndjson").toString())).expect(3);
    }

    @Test
    void malformedAndConversionFailuresPublishNothing() throws Exception {
        Path out = dir.resolve("o.ndjson");
        String bad = write(dir, "bad.xml", "<orders><order id='1'><amount>1</amount></order><order id='2'>").toString();
        CliTestSupport.Result r = run(args("-i", bad, "-o", out.toString(), "--format", "json")).expect(1);
        assertEquals("MALFORMED_XML", r.jsonOfType("error").get("category"));
        assertEquals("FAILED", r.jsonOfType("result").get("status"));
        assertFalse(Files.exists(out));
        assertEquals("", run(args("-i", bad)).expect(1).out(), "STAGED standard output: nothing");

        String wrongType = write(dir, "wt.xml", "<orders><order id='1'><amount>1</amount></order><order id='x'><amount>2</amount></order></orders>")
                .toString();
        r = run(args("-i", wrongType, "-o", out.toString(), "--format", "json")).expect(1);
        assertEquals("TRANSFORM_ERROR", r.jsonOfType("error").get("category"));
        assertFalse(Files.exists(out));
        // reject the bad record instead
        r = run(args("-i", wrongType, "-o", out.toString(), "--on-error", "reject", "--format", "json")).expect(0);
        assertEquals(1L, r.jsonOfType("result").get("rejected"));
        assertEquals("{\"id\":1,\"amount\":1,\"note\":null}\n", Files.readString(out));
        assertEquals(List.of("bad.xml", "o.ndjson", "orders.xml", "wt.xml"), listing(dir));
    }

    @Test
    void fusedNativeValidation() throws Exception {
        String xsd = write(dir, "orders.xsd", ORDERS_XSD).toString();
        run(args("-i", doc, "--schema", xsd)).expect(0);
        String bad = write(dir, "bad.xml", ValidateCommandTest.INVALID).toString();
        CliTestSupport.Result r = run(args("-i", bad, "--schema", xsd, "--format", "json")).expect(1);
        assertEquals("validation-error", r.jsonErr().get(0).get("type"));
        assertEquals("", r.out());
        r = run(args("-i", bad, "--schema", xsd, "--validation", "quarantine", "--format", "json")).expect(0);
        assertEquals("{\"id\":1,\"amount\":12.50,\"note\":null}\n", r.out());
        run(args("-i", doc, "--validation", "collect")).expect(2); // --validation without --schema
    }

    @Test
    void xsltThroughExplicitProviders() throws Exception {
        // Wiring: --provider jdk runs the JDK XSLT 1.0 bridge; saxon needs xmlith-saxon (not on this module's class path)
        String xsl = write(dir, "t.xsl", "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:output method='text'/><xsl:param name='sep' select='\",\"'/>"
                + "<xsl:template match='/'><xsl:for-each select='//order'><xsl:value-of select='@id'/><xsl:value-of select='$sep'/>"
                + "</xsl:for-each></xsl:template></xsl:stylesheet>").toString();
        CliTestSupport.Result ok = run("transform", "--xslt", xsl, "--provider", "jdk", "-i", doc, "--format", "json").expect(0);
        assertTrue(ok.out().startsWith("1,"), ok.out());
        Map<String, Object> res = ok.jsonOfType("result");
        assertEquals("COMMITTED", res.get("status"));
        assertEquals(0, run("transform", "--xslt", xsl, "-i", doc).exit(), "jdk is the default provider");
        assertTrue(run("transform", "--xslt", xsl, "--param", "sep=;", "-i", doc).expect(0).out().contains(";"), "typed parameter");
        Path out = dir.resolve("ids.txt");
        run("transform", "--xslt", xsl, "-i", doc, "-o", out.toString()).expect(0);
        assertTrue(Files.readString(out).startsWith("1,"));
        assertEquals("OUTPUT_EXISTS", run("transform", "--xslt", xsl, "-i", doc, "-o", out.toString(), "--format", "json").expect(3)
                .jsonOfType("error").get("code"), "no-clobber by default");
        run("transform", "--xslt", xsl, "-i", doc, "-o", out.toString(), "--overwrite").expect(0);
        // xmlith-saxon is on this module's test class path (in-process); ProcessTest checks the real jar without it (exit 6)
        String xsl3 = write(dir, "t3.xsl", "<xsl:stylesheet version='3.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:output method='text'/><xsl:template match='/'><xsl:value-of select=\"string-join(//order ! @id, '+')\"/>"
                + "</xsl:template></xsl:stylesheet>").toString();
        assertEquals("1+2+3", run("transform", "--xslt", xsl3, "--provider", "saxon", "-i", doc).expect(0).out(), "Saxon XSLT 3.0");
        assertEquals("XSLT_INVALID", run("transform", "--xslt", xsl3, "--provider", "jdk", "-i", doc, "--format", "json").expect(1)
                .jsonOfType("error").get("code"), "XSLT 3.0 on the JDK provider: an error, never a switch to Saxon");
        String evil = write(dir, "evil.xsl", "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:template match='/'><xsl:copy-of select=\"document('file:///etc/hosts')\"/></xsl:template></xsl:stylesheet>").toString();
        CliTestSupport.Result denied = run("transform", "--xslt", evil, "-i", doc, "--format", "json");
        assertEquals(1, denied.exit(), denied.err());
        assertTrue(String.valueOf(denied.jsonOfType("error").get("code")).contains("DENIED"), denied.err());
        assertEquals("SECURITY_POLICY", denied.jsonOfType("error").get("category"), "provider failures carry their category");
        assertEquals("", denied.out(), "nothing published after a denied access");
        Path mods = Files.createDirectories(dir.resolve("mods"));
        Files.setPosixFilePermissions(mods, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x")); // Umask independent
        Files.writeString(mods.resolve("lib.xsl"), "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:template name='n'>lib</xsl:template></xsl:stylesheet>");
        String imp = write(dir, "imp.xsl", "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:import href='lib.xsl'/><xsl:output method='text'/><xsl:template match='/'><xsl:call-template name='n'/>"
                + "</xsl:template></xsl:stylesheet>").toString();
        assertEquals("RESOLUTION_DENIED", run("transform", "--xslt", imp, "-i", doc, "--format", "json").expect(1).jsonOfType("error")
                .get("code"), "modules denied by default");
        assertEquals("lib", run("transform", "--xslt", imp, "--stylesheet-root", mods.toString(), "-i", doc).expect(0).out(),
                "approved stylesheet-module root");
        run("transform", "--xslt", imp, "--stylesheet-root", dir.resolve("absent").toString(), "-i", doc).expect(2);
        // the output may never be the input document or the stylesheet, not even with --overwrite
        byte[] before = Files.readAllBytes(Path.of(doc));
        assertEquals("OUTPUT_ALIASES_INPUT", run("transform", "--xslt", xsl, "-i", doc, "-o", doc, "--overwrite", "--format", "json")
                .expect(2).jsonOfType("error").get("code"));
        assertEquals("OUTPUT_ALIASES_INPUT", run("transform", "--xslt", xsl, "-i", doc, "-o", xsl, "--overwrite", "--format", "json")
                .expect(2).jsonOfType("error").get("code"));
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(Path.of(doc))), "input untouched");
        // limits and options are honoured or refused, never silently ignored
        assertEquals("OUTPUT_LIMIT", run("transform", "--xslt", xsl, "-i", doc, "--max-output-bytes", "2", "--format", "json").expect(4)
                .jsonOfType("error").get("code"), "--max-output-bytes bounds the provider output");
        run("transform", "--xslt", xsl, "-i", doc, "--staging-dir", dir.toString()).expect(2);
        run("transform", "--xslt", xsl, "-i", doc, "--max-staged-bytes", "1M").expect(2);
        Cancellation cancelled = new Cancellation();
        cancelled.cancel();
        Path never = dir.resolve("never.txt");
        CliTestSupport.Result c = CliTestSupport.run(new Cli(), new java.io.ByteArrayInputStream(new byte[0]), cancelled, "transform", "--xslt",
                xsl, "-i", doc, "-o", never.toString());
        assertEquals(130, c.exit(), c.err());
        assertTrue(Files.notExists(never), "cancelled before the provider run: nothing published");
        run("transform", "--xslt", xsl, "--param", "novalue", "-i", doc).expect(2);
        run("transform", "--xslt", xsl, "--provisional", "-i", doc).expect(2);
        run("transform", "--xslt", xsl, "--provider", "xalan", "-i", doc).expect(2);
        run("transform", "--provider", "jdk", "-i", doc).expect(2);
        run("transform", "--xslt", xsl, "--record", "/orders/order", "-i", doc).expect(2);
        run("transform", "--xslt", dir.resolve("none.xsl").toString(), "-i", doc).expect(3);
    }

    @Test
    void limitsAndStaging() throws Exception {
        assertEquals("OUTPUT_SIZE_LIMIT", run(args("-i", doc, "--max-output-bytes", "10", "--format", "json")).expect(4).jsonOfType("error").get("code"));
        assertEquals("OUTPUT_STAGING_LIMIT", run(args("-i", doc, "--max-staged-bytes", "10", "--format", "json")).expect(4).jsonOfType("error").get("code"));
        Path staging = Files.createDirectory(dir.resolve("staging"));
        assertEquals(NDJSON, run(args("-i", doc, "--max-staged-bytes", "10", "--staging-dir", staging.toString())).expect(0).out());
        assertEquals(List.of(), listing(staging), "staging file removed");
        assertEquals("RECORD_SIZE_LIMIT", run(args("-i", doc, "--max-record-bytes", "20", "--format", "json")).expect(4).jsonOfType("error").get("code"));
    }

    /** Regression: gzip input reaches the pipeline as a stream, so the CLI itself refuses an output that is the input. */
    @Test
    void outputMayNotAliasTheInputPlainOrGzip() throws Exception {
        assertEquals("OUTPUT_ALIASES_INPUT", run(args("-i", doc, "-o", doc, "--overwrite", "--format", "json")).expect(2).jsonOfType("error").get("code"));
        assertEquals(ORDERS, Files.readString(Path.of(doc)));
        java.io.ByteArrayOutputStream gz = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(gz)) {
            z.write(ORDERS.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Path gzFile = dir.resolve("orders.xml.gz");
        Files.write(gzFile, gz.toByteArray());
        assertEquals("OUTPUT_ALIASES_INPUT",
                run(args("-i", gzFile.toString(), "-o", gzFile.toString(), "--overwrite", "--format", "json")).expect(2).jsonOfType("error").get("code"));
        assertTrue(java.util.Arrays.equals(gz.toByteArray(), Files.readAllBytes(gzFile)), "gzip input untouched");
        assertEquals(NDJSON, run(args("-i", gzFile.toString())).expect(0).out());
    }

    @Test
    void parallelWorkersGiveTheSameOutput() {
        assertEquals(NDJSON, run(args("-i", doc, "--workers", "2")).expect(0).out());
        run(args("-i", doc, "--workers", "0")).expect(2);
    }

    @Test
    void invalidSpecificationsAreUsageErrors() {
        run("transform", "--record", "/orders/order", "-i", doc).expect(2); // no fields
        run(args("-i", doc, "--field", "x:money=amount")).expect(2); // unknown type
        run(args("-i", doc, "--field", "=amount")).expect(2);
        run(args("-i", doc, "--derive", "net=amount * 2")).expect(2); // derive needs a type
        assertEquals(2, run("transform", "--record", "/orders/order[", "--field", "a=b", "-i", doc).exit());
        run(args("-i", doc, "--to", "yaml")).expect(2);
        run(args("-i", doc, "--ns", "broken")).expect(2);
    }

    @Test
    void derivedAndConstantColumns() {
        String out = run("transform", "--record", "/orders/order", "--required", "id:long=@id", "--derive", "twice:decimal=amount * 2",
                "--constant", "src=cli", "-i", doc).expect(0).out();
        assertTrue(out.startsWith("{\"id\":1,\"twice\":25.00,\"src\":\"cli\"}\n"), out);
    }
}
