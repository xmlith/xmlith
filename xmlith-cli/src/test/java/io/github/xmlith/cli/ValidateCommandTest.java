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
import static io.github.xmlith.cli.CliTestSupport.run;
import static io.github.xmlith.cli.CliTestSupport.write;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ValidateCommandTest {
    static final String INVALID = """
            <orders>
              <order id="1"><amount>12.50</amount></order>
              <order id="x"><amount>abc</amount></order>
            </orders>
            """;

    @TempDir
    Path dir;
    String xsd;
    String doc;

    @BeforeEach
    void files() throws Exception {
        xsd = write(dir, "orders.xsd", ORDERS_XSD).toString();
        doc = write(dir, "orders.xml", ORDERS).toString();
    }

    @Test
    void validDocumentNativeAndJdk() {
        for (String engine : new String[] {"native", "jdk"}) {
            CliTestSupport.Result r = run("validate", "--engine", engine, "--schema", xsd, "--input", doc).expect(0);
            assertEquals("", r.out(), "data stream stays empty");
            assertTrue(r.err().contains(": VALID ("), r.err());
        }
        // the default engine is native
        assertTrue(run("validate", "--schema", xsd, "--input", doc).expect(0).err().contains("native record profile"));
    }

    @Test
    void invalidDocumentReportsLocatedErrorsNative() throws Exception {
        String bad = write(dir, "bad.xml", INVALID).toString();
        CliTestSupport.Result r = run("validate", "--schema", xsd, "--input", bad).expect(1);
        assertEquals("", r.out());
        assertTrue(r.err().contains(bad + ":3:"), r.err());
        assertTrue(r.err().contains("invalid: VALUE_LEXICAL"), r.err());
        assertTrue(r.err().contains(": INVALID ("), r.err());
        assertFalse(r.err().contains("abc"), "instance values are never echoed (redacted diagnostics)");

        r = run("validate", "--schema", xsd, "--input", bad, "--format", "json").expect(1);
        List<Map<String, Object>> lines = r.jsonErr();
        Map<String, Object> first = lines.get(0);
        assertEquals("validation-error", first.get("type"));
        assertEquals("VALUE_LEXICAL", first.get("code"));
        assertEquals(3L, first.get("line"));
        assertTrue(first.get("column") instanceof Long);
        assertTrue(first.get("offset") instanceof Long);
        Map<String, Object> result = r.jsonOfType("result");
        assertEquals("INVALID", result.get("status"));
        assertEquals(1L, result.get("exit"));
        assertEquals("native", result.get("engine"));
    }

    @Test
    void invalidDocumentJdkEngine() throws Exception {
        String bad = write(dir, "bad.xml", INVALID).toString();
        CliTestSupport.Result r = run("validate", "--engine", "jdk", "--schema", xsd, "--input", bad, "--format", "json").expect(1);
        Map<String, Object> e = r.jsonOfType("validation-error");
        assertEquals("PROVIDER_CONSTRAINT", e.get("code"));
        assertEquals(3L, e.get("line"));
        assertEquals("jdk", r.jsonOfType("result").get("engine"));
    }

    @Test
    void failFastStopsAtTheFirstError() throws Exception {
        String bad = write(dir, "bad.xml", INVALID).toString();
        CliTestSupport.Result r = run("validate", "--schema", xsd, "--input", bad, "--policy", "fail-fast", "--format", "json").expect(1);
        long errors = r.jsonErr().stream().filter(m -> "validation-error".equals(m.get("type"))).count();
        assertEquals(1, errors);
    }

    /** Reaching --max-errors means INVALID (exit 1), not a limit failure (exit 4), for both engines. */
    @Test
    void errorCapIsInvalidNotALimitFailure() throws Exception {
        String bad = write(dir, "bad.xml", INVALID).toString();
        for (String engine : new String[] {"native", "jdk"}) {
            CliTestSupport.Result r = run("validate", "--engine", engine, "--schema", xsd, "--input", bad, "--max-errors", "1", "--format", "json")
                    .expect(1);
            assertEquals(1, r.jsonErr().stream().filter(m -> "validation-error".equals(m.get("type"))).count(), engine);
            Map<String, Object> res = r.jsonOfType("result");
            assertEquals(true, res.get("errorLimitReached"), engine);
            assertEquals("INVALID", res.get("status"), engine);
            assertTrue(run("validate", "--engine", engine, "--schema", xsd, "--input", bad, "--max-errors", "1").expect(1).err()
                    .contains("error limit reached"), engine);
        }
        run("validate", "--schema", xsd, "--input", bad, "--max-errors", "0").expect(2);
    }

    @Test
    void recordSelectionAndQuarantine() throws Exception {
        CliTestSupport.Result r = run("validate", "--schema", xsd, "--record", "/orders/order", "--input", doc, "--format", "json").expect(0);
        assertEquals(3L, r.jsonOfType("result").get("recordsSeen"));
        String bad = write(dir, "bad.xml", INVALID).toString();
        r = run("validate", "--schema", xsd, "--record", "/orders/order", "--policy", "quarantine", "--input", bad, "--format", "json").expect(1);
        Map<String, Object> res = r.jsonOfType("result");
        assertEquals("VALID_WITH_REJECTS", res.get("status"));
        assertEquals(1L, res.get("recordsQuarantined"));
        assertEquals(2L, r.jsonOfType("validation-error").get("record"));
    }

    @Test
    void malformedDoctypeAndLimits() throws Exception {
        String malformed = write(dir, "m.xml", "<orders>\n  <order id=\"1\"></orderx>\n</orders>").toString();
        CliTestSupport.Result r = run("validate", "--schema", xsd, "--input", malformed).expect(1);
        assertTrue(r.err().contains("MISMATCHED_END_TAG (MALFORMED_XML) at " + malformed + ":2:"), r.err());

        String doctype = write(dir, "d.xml", "<!DOCTYPE orders [<!ENTITY x 'y'>]><orders/>").toString();
        r = run("validate", "--schema", xsd, "--input", doctype, "--format", "json").expect(1);
        assertEquals("SECURITY_POLICY", r.jsonOfType("error").get("category"));

        r = run("validate", "--schema", xsd, "--input", doc, "--max-depth", "1", "--format", "json").expect(4);
        Map<String, Object> e = r.jsonOfType("error");
        assertEquals("DEPTH_LIMIT", e.get("code"));
        assertEquals(1L, e.get("limit"));
    }

    @Test
    void missingFilesAreIoErrors() {
        assertTrue(run("validate", "--schema", xsd, "--input", dir.resolve("nope.xml").toString()).expect(3).err().contains("no such file"));
        run("validate", "--schema", dir.resolve("nope.xsd").toString(), "--input", doc).expect(3);
    }

    @Test
    void schemaOutsideTheNativeProfileNeedsTheJdkEngine() throws Exception {
        String patternXsd = write(dir, "p.xsd", """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                  <xs:element name="code"><xs:simpleType><xs:restriction base="xs:string">
                    <xs:pattern value="[A-Z]+"/></xs:restriction></xs:simpleType></xs:element>
                </xs:schema>""").toString();
        String code = write(dir, "c.xml", "<code>ABC</code>").toString();
        CliTestSupport.Result r = run("validate", "--schema", patternXsd, "--input", code, "--format", "json").expect(1);
        assertEquals("SCHEMA_UNSUPPORTED", r.jsonOfType("schema-diagnostic").get("code"));
        assertTrue(String.valueOf(r.jsonOfType("warning").get("message")).contains("--engine jdk"));
        run("validate", "--engine", "jdk", "--schema", patternXsd, "--input", code).expect(0);
    }

    @Test
    void stdinAndGzipInput() throws Exception {
        run(ORDERS.getBytes(StandardCharsets.UTF_8), "validate", "--schema", xsd, "--input", "-").expect(0);
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(gz)) {
            z.write(ORDERS.getBytes(StandardCharsets.UTF_8));
        }
        Path gzFile = dir.resolve("orders.xml.gz");
        Files.write(gzFile, gz.toByteArray());
        run("validate", "--schema", xsd, "--input", gzFile.toString()).expect(0);
        run(gz.toByteArray(), "validate", "--schema", xsd, "--input", "-").expect(0);
        // forcing gzip off on gzip bytes: not XML
        run("validate", "--schema", xsd, "--input", gzFile.toString(), "--gzip", "no").expect(1);
    }

    @Test
    void usageErrors() {
        run("validate", "--engine", "jdk", "--record", "/orders/order", "--schema", xsd, "--input", doc).expect(2);
        run("validate", "--engine", "xerces", "--schema", xsd, "--input", doc).expect(2);
        run("validate", "--policy", "quarantine", "--schema", xsd, "--input", doc).expect(2);
        run("validate", "--record", "orders/order", "--schema", xsd, "--input", doc).expect(2);
        run("validate", "--record", "/p:orders", "--schema", xsd, "--input", doc).expect(2);
    }
}
