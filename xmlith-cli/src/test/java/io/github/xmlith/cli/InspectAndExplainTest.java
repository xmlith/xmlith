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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.cli.CliTestSupport.ORDERS;
import static io.github.xmlith.cli.CliTestSupport.run;
import static io.github.xmlith.cli.CliTestSupport.write;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Query;

class InspectAndExplainTest {
    @TempDir
    Path dir;

    @SuppressWarnings("unchecked")
    static Map<String, Object> json(String s) {
        return (Map<String, Object>) CliTestSupport.MiniJson.parse(s.trim());
    }

    @Test
    void inspectFactsAsText() throws Exception {
        String doc = write(dir, "orders.xml", ORDERS).toString();
        CliTestSupport.Result r = run("inspect", "-i", doc).expect(0);
        String out = r.out();
        for (String line : new String[] {"well-formed: yes", "encoding: UTF-8", "declared-encoding: UTF-8", "xml-version: 1.0",
            "root: orders", "max-depth: 3", "elements: 9", "attributes: 3", "comments: 0", "size-bytes: " + Files.size(Path.of(doc)),
            "gzip: no"}) {
            assertTrue(out.contains(line + "\n"), line + " in:\n" + out);
        }
        assertEquals("", r.err());
    }

    @Test
    void inspectFactsAsJsonWithNamespacesAndUtf16() throws Exception {
        String xml = "<?xml version='1.0' encoding='UTF-16'?><t:a xmlns:t='urn:t' xmlns='urn:d'><b/><!--c--><?pi x?><![CDATA[z]]></t:a>";
        Path p = dir.resolve("u16.xml");
        Files.write(p, xml.getBytes(StandardCharsets.UTF_16)); // with BOM, big-endian
        Map<String, Object> f = json(run("inspect", "-i", p.toString(), "--to", "json").expect(0).out());
        assertEquals(true, f.get("wellFormed"));
        assertEquals("UTF-16BE", f.get("encoding"));
        assertEquals("UTF-16", f.get("declaredEncoding"));
        assertEquals("t:a", f.get("root"));
        assertEquals("urn:t", f.get("rootNamespace"));
        assertEquals(2L, f.get("elements"));
        assertEquals(0L, f.get("attributes"), "namespace declarations are not attributes");
        assertEquals(2L, f.get("namespaceDeclarations"));
        assertEquals(1L, f.get("comments"));
        assertEquals(1L, f.get("processingInstructions"));
        assertEquals(1L, f.get("cdataSections"));
        List<?> ns = (List<?>) f.get("namespaces");
        assertEquals(2, ns.size());
        assertEquals(Map.of("prefix", "t", "uri", "urn:t"), ns.get(0));
        assertEquals(Map.of("prefix", "", "uri", "urn:d"), ns.get(1));
    }

    @Test
    void inspectMalformedPrintsFactsUpToTheErrorAndExitsOne() throws Exception {
        String doc = write(dir, "bad.xml", "<a><b x='1'/>\n<c></a>").toString();
        CliTestSupport.Result r = run("inspect", "-i", doc, "--to", "json", "--format", "json").expect(1);
        Map<String, Object> f = json(r.out());
        assertEquals(false, f.get("wellFormed"));
        @SuppressWarnings("unchecked")
        Map<String, Object> e = (Map<String, Object>) f.get("error");
        assertEquals("MISMATCHED_END_TAG", e.get("code"));
        assertEquals(2L, e.get("line"));
        assertEquals(3L, f.get("elements"));
        assertEquals("MISMATCHED_END_TAG", r.jsonOfType("error").get("code"));
    }

    @Test
    void inspectGzipStdinAndLimits() throws Exception {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(gz)) {
            z.write(ORDERS.getBytes(StandardCharsets.UTF_8));
        }
        Map<String, Object> f = json(run(gz.toByteArray(), "inspect", "-i", "-", "--to", "json").expect(0).out());
        assertEquals(true, f.get("gzip"));
        assertEquals(null, f.get("sizeBytes"));
        @SuppressWarnings("unchecked")
        Map<String, Object> s = (Map<String, Object>) f.get("gzipStats");
        assertEquals((long) ORDERS.getBytes(StandardCharsets.UTF_8).length, s.get("decompressedBytes"));
        assertEquals(1L, s.get("members"));

        String doc = write(dir, "orders.xml", ORDERS).toString();
        CliTestSupport.Result r = run("inspect", "-i", doc, "--max-attributes", "0").expect(4);
        assertEquals("", r.out(), "a limit failure is not a document fact");
        assertTrue(r.err().contains("ATTRIBUTE_COUNT_LIMIT"), r.err());
        // corrupt gzip is rejected input
        byte[] corrupt = gz.toByteArray().clone();
        corrupt[corrupt.length / 2] ^= 0x55;
        corrupt[corrupt.length - 5] ^= 0x55;
        assertEquals(1, run(corrupt, "inspect", "-i", "-").exit());
    }

    @Test
    void explainQueryMatchesTheLibrary() {
        String q = "/orders/order[amount > 100]/@id";
        CliTestSupport.Result r = run("explain", "-q", q).expect(0);
        String expected = Query.compile(q, Namespaces.none()).explain();
        assertEquals(expected.endsWith("\n") ? expected : expected + "\n", r.out());
        Map<String, Object> j = json(run("explain", "-q", SelectCommandTest.INDEXED_QUERY, "--to", "json").expect(0).out());
        assertEquals("query", j.get("kind"));
        assertEquals("INDEX_REQUIRED", j.get("strategy"));
        assertTrue(((List<?>) j.get("reasons")).size() >= 1);
        assertTrue(String.valueOf(j.get("explain")).contains("INDEX_REQUIRED"));
    }

    @Test
    void explainTransform() {
        String out = run("explain", "--record", "/orders/order", "--required", "id:long=@id", "--field", "amount:decimal=amount",
                "--output-format", "csv").expect(0).out();
        assertTrue(out.contains("/orders/order"), out);
        Map<String, Object> j = json(run("explain", "--record", "/orders/order", "--required", "id:long=@id", "--to", "json").expect(0).out());
        assertEquals("transform", j.get("kind"));
        run("explain", "-q", "/a", "--record", "/a").expect(2);
        run("explain", "-q", "/a", "--field", "x=y").expect(2);
        run("explain", "-q", "/a[").expect(2);
    }
}
