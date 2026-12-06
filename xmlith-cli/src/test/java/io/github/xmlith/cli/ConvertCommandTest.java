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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.cli.CliTestSupport.ORDERS;
import static io.github.xmlith.cli.CliTestSupport.listing;
import static io.github.xmlith.cli.CliTestSupport.run;
import static io.github.xmlith.cli.CliTestSupport.write;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConvertCommandTest {
    @TempDir
    Path dir;
    String doc;

    @BeforeEach
    void files() throws Exception {
        doc = write(dir, "orders.xml", ORDERS).toString();
    }

    static String[] args(String... extra) {
        List<String> a = new ArrayList<>(List.of("convert", "--record", "/orders/order", "--required", "id:long=@id", "--field",
                "amount:decimal=amount"));
        a.addAll(List.of(extra));
        return a.toArray(String[]::new);
    }

    @Test
    void formatFollowsTheOutputExtension() throws Exception {
        Path csv = dir.resolve("o.csv");
        run(args("-i", doc, "-o", csv.toString())).expect(0);
        assertEquals("id,amount\r\n1,12.50\r\n2,0\r\n3,250.00\r\n", Files.readString(csv));
        Path json = dir.resolve("o.json");
        run(args("-i", doc, "-o", json.toString())).expect(0);
        assertTrue(Files.readString(json).startsWith("[{\"id\":1"));
        Path nd = dir.resolve("o.jsonl");
        run(args("-i", doc, "-o", nd.toString())).expect(0);
        assertEquals("{\"id\":1,\"amount\":12.50}\n{\"id\":2,\"amount\":0}\n{\"id\":3,\"amount\":250.00}\n", Files.readString(nd));
        assertEquals(Files.readString(nd), run(args("-i", doc)).expect(0).out(), "stdout default: ndjson");
        assertEquals(Files.readString(csv), run(args("-i", doc, "--to", "csv")).expect(0).out());
    }

    @Test
    void typedOutputsNeedTheOptionalAdapters() {
        // xmlith-cli never depends on xmlith-arrow / xmlith-parquet (Enforcer), so they are absent here
        for (String f : new String[] {"arrow", "parquet"}) {
            Path out = dir.resolve("o." + f);
            CliTestSupport.Result r = run(args("-i", doc, "-o", out.toString(), "--decimal", "amount=18,2", "--format", "json")).expect(6);
            Map<String, Object> e = r.jsonOfType("error");
            assertEquals("ADAPTER_UNAVAILABLE", e.get("code"));
            assertTrue(String.valueOf(e.get("message")).contains("xmlith-" + f), e.toString());
            assertFalse(Files.exists(out));
            assertFalse(new TypedAdapters(Map.of(f, f.equals("arrow") ? TypedAdapters.ARROW : TypedAdapters.PARQUET),
                    getClass().getClassLoader()).available(f));
        }
    }

    private Cli fakeCli(Class<?> sink) {
        TypedAdapters.Adapter fake = new TypedAdapters.Adapter("arrow", sink.getName(), FakeTypedSink.FakeOptions.class.getName(),
                "xml-fake", ".arrow");
        return new Cli(new TypedAdapters(Map.of("arrow", fake), getClass().getClassLoader()), XsltProviders.standard());
    }

    private CliTestSupport.Result runFake(Class<?> sink, String... argv) {
        return CliTestSupport.run(fakeCli(sink), new ByteArrayInputStream(new byte[0]), new Cancellation(), argv);
    }

    @Test
    void discoveredAdapterRunsTheTypedPipelineStagedAndNoClobber() throws Exception {
        Path out = dir.resolve("o.arrow");
        CliTestSupport.Result r = runFake(FakeTypedSink.class, args("-i", doc, "-o", out.toString(), "--decimal", "amount=18,2", "--format", "json"))
                .expect(0);
        assertEquals(3L, r.jsonOfType("result").get("emitted"));
        assertTrue(Files.size(out) > 0);
        assertEquals("", r.out());
        // no-clobber, and --overwrite is refused for adapters that cannot replace
        Map<String, Object> exists = runFake(FakeTypedSink.class, args("-i", doc, "-o", out.toString(), "--decimal", "amount=18,2", "--format",
                "json")).expect(3).jsonOfType("error");
        assertEquals("OUTPUT_EXISTS", exists.get("code"));
        assertTrue(String.valueOf(exists.get("message")).contains("remove it first"), "no --overwrite hint for typed outputs: " + exists);
        assertEquals(1L, r.jsonOfType("result").get("typedLogicalBytes") instanceof Long ? 1L : 0L);
        assertTrue(runFake(FakeTypedSink.class, args("-i", doc, "-o", out.toString(), "--decimal", "amount=18,2", "--overwrite")).expect(2).err()
                .contains("no-clobber"));
        // a malformed input publishes nothing
        String bad = write(dir, "bad.xml", "<orders><order id='1'><amount>1</amount></order>").toString();
        Path out2 = dir.resolve("o2.arrow");
        runFake(FakeTypedSink.class, args("-i", bad, "-o", out2.toString(), "--decimal", "amount=18,2")).expect(1);
        assertFalse(Files.exists(out2));
        assertEquals(List.of("bad.xml", "o.arrow", "orders.xml"), listing(dir));
    }

    @Test
    void adapterJarWithoutItsDependenciesIsUnavailableNotACrash() {
        CliTestSupport.Result r = runFake(FakeTypedSink.Broken.class, args("-i", doc, "-o", dir.resolve("o.arrow").toString(), "--decimal",
                "amount=18,2", "--format", "json")).expect(6);
        assertTrue(String.valueOf(r.jsonOfType("error").get("message")).contains("dependencies are incomplete"));
    }

    @Test
    void typedMappingErrorsAreUsageErrors() {
        Path out = dir.resolve("o.arrow");
        // DECIMAL needs an explicit precision/scale (library rule), reported before anything is written
        assertTrue(runFake(FakeTypedSink.class, args("-i", doc, "-o", out.toString())).expect(2).err().contains("decimal"));
        runFake(FakeTypedSink.class, args("-i", doc, "-o", out.toString(), "--decimal", "amount=18")).expect(2);
        runFake(FakeTypedSink.class, args("-i", doc, "-o", out.toString(), "--decimal", "nosuch=18,2")).expect(2);
        runFake(FakeTypedSink.class, args("-i", doc, "--to", "arrow", "--decimal", "amount=18,2")).expect(2); // stdout
        runFake(FakeTypedSink.class, args("-i", doc, "-o", out.toString(), "--decimal", "amount=18,2", "--provisional")).expect(2);
        run(args("-i", doc, "--to", "csv", "--decimal", "amount=18,2")).expect(2); // typed option on a text format
        assertFalse(Files.exists(out));
    }

    @Test
    void adapterRegistryLookups() {
        TypedAdapters a = TypedAdapters.standard();
        assertEquals("arrow", a.byExtension("x.arrow").format());
        assertEquals("parquet", a.byExtension("x.parquet").format());
        assertEquals(null, a.byExtension("x.csv"));
        assertThrows(CliException.class, () -> a.openFile("arrow", dir.resolve("x.arrow")));
    }
}
