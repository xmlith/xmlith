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
import static io.github.xmlith.cli.CliTestSupport.listing;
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

class SelectCommandTest {
    /** INDEX_REQUIRED (rule I1: // after a predicated step). */
    static final String INDEXED_QUERY = "/orders/order[@id = '1']//note";

    @TempDir
    Path dir;
    String doc;

    @BeforeEach
    void files() throws Exception {
        doc = write(dir, "orders.xml", ORDERS).toString();
    }

    @Test
    void streamingValuesOnStdoutOnlyData() {
        CliTestSupport.Result r = run("select", "-q", "/orders/order/@id", "-i", doc).expect(0);
        assertEquals("1\n2\n3\n", r.out());
        assertEquals("", r.err(), "success is silent on stderr (human, not verbose)");
        r = run("select", "-q", "/orders/order/@id", "-i", doc, "--verbose").expect(0);
        assertEquals("1\n2\n3\n", r.out());
        assertTrue(r.err().contains("3 result(s), STREAMABLE streaming"), r.err());
    }

    @Test
    void ndjsonAndJsonDiagnostics() {
        CliTestSupport.Result r = run("select", "-q", "/orders/order/amount", "-i", doc, "--to", "ndjson", "--format", "json").expect(0);
        List<String> lines = List.of(r.out().split("\n"));
        assertEquals(3, lines.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) CliTestSupport.MiniJson.parse(lines.get(0));
        assertEquals(0L, first.get("ordinal"));
        assertEquals("ELEMENT", first.get("kind"));
        assertEquals("12.50", first.get("value"));
        assertEquals(false, first.get("nil"));
        Map<String, Object> res = r.jsonOfType("result");
        assertEquals("COMMITTED", res.get("status"));
        assertEquals(3L, res.get("results"));
        assertEquals("STREAMABLE", res.get("strategy"));
    }

    @Test
    void predicatesAndTypedVariables() {
        assertEquals("1\n3\n", run("select", "-q", "/orders/order[amount > $min]/@id", "--var", "min:decimal=10", "-i", doc).expect(0).out());
        run("select", "-q", "/orders/order[amount > $min]/@id", "--var", "min:decimal=ten", "-i", doc).expect(2);
        run("select", "-q", "/orders/order[amount > $min]/@id", "-i", doc).expect(2); // undeclared variable
    }

    @Test
    void indexRequiredPlansRunOnAnIndex() throws Exception {
        CliTestSupport.Result r = run("select", "-q", INDEXED_QUERY, "-i", doc, "--format", "json").expect(0);
        assertEquals("first\n", r.out());
        assertEquals(true, r.jsonOfType("result").get("indexed"));
        assertEquals("INDEX_REQUIRED", r.jsonOfType("result").get("strategy"));
        // standard input is read (bounded) into the index snapshot
        assertEquals("first\n", run(ORDERS.getBytes(StandardCharsets.UTF_8), "select", "-q", INDEXED_QUERY, "-i", "-").expect(0).out());
        // forcing streaming is refused; forcing an index on a streamable plan works
        assertEquals("QUERY_REQUIRES_INDEX",
                run("select", "-q", INDEXED_QUERY, "-i", doc, "--strategy", "stream", "--format", "json").expect(2).jsonOfType("error").get("code"));
        assertEquals("1\n2\n3\n", run("select", "-q", "/orders/order/@id", "-i", doc, "--strategy", "index").expect(0).out());
        // gzip input cannot be indexed
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(gz)) {
            z.write(ORDERS.getBytes(StandardCharsets.UTF_8));
        }
        Path gzFile = dir.resolve("orders.xml.gz");
        Files.write(gzFile, gz.toByteArray());
        run("select", "-q", INDEXED_QUERY, "-i", gzFile.toString()).expect(2);
        assertEquals("1\n2\n3\n", run("select", "-q", "/orders/order/@id", "-i", gzFile.toString()).expect(0).out());
    }

    @Test
    void invalidAndUnsupportedQueriesAreUsageErrors() {
        assertEquals("QUERY_INVALID", run("select", "-q", "/orders/order[", "-i", doc, "--format", "json").expect(2).jsonOfType("error").get("code"));
        assertEquals("QUERY_UNSUPPORTED",
                run("select", "-q", "/orders/order[1]", "-i", doc, "--format", "json").expect(2).jsonOfType("error").get("code"));
    }

    @Test
    void fileOutputIsStagedAndNoClobber() throws Exception {
        Path out = dir.resolve("ids.txt");
        run("select", "-q", "/orders/order/@id", "-i", doc, "-o", out.toString()).expect(0);
        assertEquals("1\n2\n3\n", Files.readString(out));
        Files.writeString(out, "precious");
        CliTestSupport.Result r = run("select", "-q", "/orders/order/@id", "-i", doc, "-o", out.toString(), "--format", "json").expect(3);
        assertEquals("OUTPUT_EXISTS", r.jsonOfType("error").get("code"));
        assertEquals("precious", Files.readString(out), "existing output untouched");
        run("select", "-q", "/orders/order/@id", "-i", doc, "-o", out.toString(), "--overwrite").expect(0);
        assertEquals("1\n2\n3\n", Files.readString(out));
        assertEquals(List.of("ids.txt", "orders.xml"), listing(dir), "no staging leftovers");
    }

    @Test
    void malformedInputPublishesNothing() throws Exception {
        String bad = write(dir, "bad.xml", "<orders><order id='1'/><order id='2'/><oops></orders>").toString();
        Path out = dir.resolve("ids.txt");
        CliTestSupport.Result r = run("select", "-q", "/orders/order/@id", "-i", bad, "-o", out.toString()).expect(1);
        assertTrue(r.err().contains("MALFORMED_XML"), r.err());
        assertFalse(Files.exists(out));
        assertEquals(List.of("bad.xml", "orders.xml"), listing(dir), "staging file discarded");
        // standard output: STAGED by default, nothing before the whole document is checked
        r = run("select", "-q", "/orders/order/@id", "-i", bad).expect(1);
        assertEquals("", r.out());
        // provisional: results are written as produced (documented: discard on a non-zero exit)
        r = run("select", "-q", "/orders/order/@id", "-i", bad, "--provisional").expect(1);
        assertEquals("1\n2\n", r.out());
    }

    @Test
    void limits() throws Exception {
        CliTestSupport.Result r = run("select", "-q", "/orders/order/@id", "-i", doc, "--max-results", "2", "--format", "json").expect(4);
        assertEquals("LIMIT_EXCEEDED", r.jsonOfType("error").get("category"));
        assertEquals("", r.out());
        r = run("select", "-q", "/orders/order/@id", "-i", doc, "--max-output-bytes", "3", "--format", "json").expect(4);
        assertEquals("OUTPUT_SIZE_LIMIT", r.jsonOfType("error").get("code"));
        assertEquals("", r.out());
        r = run("select", "-q", "/orders/order/@id", "-i", doc, "--max-input-bytes", "20", "--format", "json").expect(4);
        assertEquals("INPUT_SIZE_LIMIT", r.jsonOfType("error").get("code"));
        run("select", "-q", "/orders/order/@id", "-i", doc, "--max-depth", "0").expect(2);
    }

    @Test
    void outputMayNotAliasTheInput() throws Exception {
        CliTestSupport.Result r = run("select", "-q", "/orders/order/@id", "-i", doc, "-o", doc, "--overwrite", "--format", "json").expect(2);
        assertEquals("OUTPUT_ALIASES_INPUT", r.jsonOfType("error").get("code"));
        assertEquals(ORDERS, Files.readString(Path.of(doc)));
    }
}
