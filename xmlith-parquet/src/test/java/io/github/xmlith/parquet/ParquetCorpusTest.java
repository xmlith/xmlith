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
package io.github.xmlith.parquet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.parquet.Support.E;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.PyArrowReadback;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/** The shared semantic corpus through the Parquet adapter: Hardwood and pinned-pyarrow readback equal the expected lines. */
class ParquetCorpusTest {
    /** Physical Parquet schema of the corpus mapping: name|PHYSICAL|REPETITION|typeLength|logical. */
    static final List<String> CORPUS_COLUMNS = List.of("id|INT64|REQUIRED|-|-", "s|BYTE_ARRAY|OPTIONAL|-|STRING", "s__presence|INT32|REQUIRED|-|INT_8",
            "s2|BYTE_ARRAY|OPTIONAL|-|STRING", "i|INT32|OPTIONAL|-|-", "l|INT64|OPTIONAL|-|-", "bi|FIXED_LEN_BYTE_ARRAY|OPTIONAL|16|DECIMAL(38, 0)",
            "d|FIXED_LEN_BYTE_ARRAY|OPTIONAL|16|DECIMAL(20, 4)", "dr|INT64|OPTIONAL|-|DECIMAL(10, 2)", "dt|BYTE_ARRAY|OPTIONAL|-|STRING",
            "f|DOUBLE|OPTIONAL|-|-", "b|BOOLEAN|OPTIONAL|-|-", "dd|INT32|OPTIONAL|-|DATE", "ts|INT64|OPTIONAL|-|TIMESTAMP(MICROS, local)",
            "ot|INT64|OPTIONAL|-|TIMESTAMP(MICROS, UTC)", "ot__offset|INT32|OPTIONAL|-|-", "df|INT64|REQUIRED|-|-");
    /** The schema pyarrow 26.0.1 infers from the file (no ARROW:schema metadata is written). */
    static final String PYARROW_SCHEMA = "id:int64,s:string,s__presence:int8,s2:string,i:int32,l:int64,bi:decimal128(38, 0),"
            + "d:decimal128(20, 4),dr:decimal128(10, 2),dt:string,f:double,b:bool,dd:date32[day],ts:timestamp[us],ot:timestamp[us, tz=UTC],"
            + "ot__offset:int32,df:int64";

    @Test
    void parquetNullabilityFollowsTheMapping() {
        BatchSchema s = TypedCorpus.schema();
        assertEquals(TypedCorpus.COLUMNS.size(), CORPUS_COLUMNS.size());
        for (int i = 0; i < s.size(); i++) {
            BatchColumn c = s.column(i);
            assertTrue(CORPUS_COLUMNS.get(i).startsWith(c.name() + "|"), c.name());
            assertEquals(c.nullable() ? "OPTIONAL" : "REQUIRED", CORPUS_COLUMNS.get(i).split("\\|")[2], c.name());
        }
    }

    @ParameterizedTest
    @EnumSource(ParquetOptions.Codec.class)
    void stagedCorpusReadsBackExactly(ParquetOptions.Codec codec, @TempDir Path dir) throws Exception {
        String expected = TypedCorpus.expected();
        ParquetOptions po = ParquetOptions.defaults().withCodec(codec);
        for (TypedOptions t : List.of(TypedOptions.defaults().withDigest(true), TypedOptions.defaults().withChunk(1, 1L << 20).withDigest(true),
                TypedOptions.defaults().withChunk(4, 300).withDigest(true), TypedOptions.defaults().withChunk(5, 1L << 20).withDigest(true))) {
            Path out = dir.resolve("corpus-" + t.maxChunkRows() + "-" + t.maxChunkBytes() + ".parquet");
            TypedReport r = Support.staged(out, TypedCorpus.feedBytes(), po, t);
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            assertEquals(TypedCorpus.ROWS.size(), r.rows());
            List<String> lines = new ArrayList<>();
            ParquetReadback.Result rb = ParquetReadback.read(out, lines::add);
            assertEquals(expected, Support.text(lines), "Hardwood readback, chunking " + t);
            assertEquals(Support.sha(expected), rb.typedSha256());
            assertEquals(expected.length(), rb.logicalBytes());
            {
                assertEquals(r.sha256(), rb.typedSha256(), "the engine's canonical digest equals the readback digest");
            }
            assertEquals(6, rb.footerRows());
            assertEquals(1, rb.rowGroups());
            assertEquals(List.of(codec.name()), rb.codecs());
            assertEquals(CORPUS_COLUMNS, rb.columns());
            assertEquals(TypedCorpus.schema().identity(), rb.metadata().get("xmlith.typed.schema"));
            assertEquals("1", rb.metadata().get("xmlith.typed.profile"));
            assertEquals(po.identity(), rb.metadata().get("xmlith.parquet.layout"));
            String cols = rb.metadata().get("xmlith.typed.columns");
            assertTrue(cols.startsWith("[{\"name\":\"id\",\"role\":\"value\",\"kind\":\"INT64\",\"source\":0,\"sourceType\":\"LONG\""), cols);
            assertTrue(cols.contains("{\"name\":\"s__presence\",\"role\":\"presence\",\"kind\":\"PRESENCE\""), cols);
            assertTrue(cols.contains("{\"name\":\"dr\",\"role\":\"value\",\"kind\":\"DECIMAL\",\"source\":7,\"sourceType\":\"DECIMAL\",\"nullable\":true,"
                    + "\"precision\":10,\"scale\":2,\"rounding\":\"HALF_EVEN\""), cols);
            assertTrue(cols.contains("{\"name\":\"ot__offset\",\"role\":\"offset\",\"kind\":\"OFFSET_SECONDS\""), cols);
            assertTrue(rb.createdBy().startsWith("hardwood version 1.1.0.CR1"), rb.createdBy());
        }
        assertEquals(List.of(), Support.staging(dir), "no staging leftovers");
    }

    @ParameterizedTest
    @EnumSource(ParquetOptions.Codec.class)
    void pyarrowReadsTheStagedCorpusExactly(ParquetOptions.Codec codec, @TempDir Path dir) throws Exception {
        Path out = dir.resolve("corpus.parquet");
        TypedReport r = Support.staged(out, TypedCorpus.feedBytes(), ParquetOptions.defaults().withCodec(codec), TypedOptions.defaults()
                .withChunk(4, 1L << 20));
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        Support.keep(out, "corpus-staged-" + codec + ".parquet");
        PyArrowReadback.Result py = PyArrowReadback.read(out);
        assertEquals("# rows=6 schema=" + PYARROW_SCHEMA, py.header());
        assertEquals(TypedCorpus.expected(), py.text());
    }

    @ParameterizedTest
    @EnumSource(ParquetOptions.Codec.class)
    void batchPartsReadBackExactly(ParquetOptions.Codec codec, @TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        Path out = dir.resolve("out");
        ParquetOptions po = ParquetOptions.defaults().withCodec(codec);
        BatchReport r = Support.batches(in, out, TypedCorpus.schema(), po);
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(3, r.batchesCommitted());
        List<Path> parts = Support.parts(out);
        assertEquals(3, parts.size());
        assertEquals(TypedCorpus.expected(), Support.partsText(out));
        StringBuilder py = new StringBuilder();
        for (Path p : parts) {
            Support.keep(p, "corpus-batches-" + codec + "-" + p.getFileName());
            PyArrowReadback.Result x = PyArrowReadback.read(p);
            assertEquals("# rows=2 schema=" + PYARROW_SCHEMA, x.header(), p.toString());
            py.append(x.text());
        }
        assertEquals(TypedCorpus.expected(), py.toString(), "pyarrow readback of every part");
        // the manifest: run, identity, per part name, file SHA-256, canonical typed SHA-256, rows; chain
        List<String> m = Files.readAllLines(out.resolve(ParquetTypedSink.MANIFEST), StandardCharsets.UTF_8);
        assertEquals(5, m.size());
        assertTrue(m.get(0).matches("\\{\"format\":\"xmlith-parquet-batches\",\"version\":1,\"status\":\"COMPLETE\",\"run\":\"[0-9a-f-]{36}\","
                + "\"identity\":\"[0-9a-f]{64}\",\"schema\":\"" + TypedCorpus.schema().identity() + "\",\"codec\":\"" + codec
                + "\",\"batches\":3,\"records\":6,\"parts\":\\["), m.get(0));
        Pattern line = Pattern.compile("\\{\"name\":\"(part-\\d{8}\\.parquet)\",\"sha256\":\"([0-9a-f]{64})\",\"typedSha256\":\"([0-9a-f]{64})\","
                + "\"rows\":(\\d+)\\},?");
        List<String> exp = Support.lines(TypedCorpus.expected());
        String chain = "";
        for (int i = 0; i < 3; i++) {
            Matcher x = line.matcher(m.get(1 + i));
            assertTrue(x.matches(), m.get(1 + i));
            assertEquals(parts.get(i).getFileName().toString(), x.group(1));
            assertEquals(ParquetTypedSink.fileDigest(parts.get(i)), x.group(2), "file SHA-256");
            String typed = Support.sha(exp.get(2 * i) + "\n" + exp.get(2 * i + 1) + "\n");
            assertEquals(typed, x.group(3), "canonical typed SHA-256 computed from the expected lines");
            assertEquals("2", x.group(4));
            chain = io.github.xmlith.pipeline.FileBatchSink.chain(chain, typed);
        }
        assertEquals("],\"chain\":\"" + chain + "\"}", m.get(4));
        assertEquals(List.of(), Support.staging(out));
    }

    /** A tiny row-group target produces several row groups (and many pages); readback is unchanged. */
    @ParameterizedTest
    @EnumSource(ParquetOptions.Codec.class)
    void multipleRowGroupsAndPages(ParquetOptions.Codec codec, @TempDir Path dir) throws Exception {
        Path out = dir.resolve("groups.parquet");
        ParquetOptions po = ParquetOptions.defaults().withCodec(codec).withRowGroupTarget(1L << 20, 2).withPageTarget(4, 1);
        TypedReport r = Support.staged(out, TypedCorpus.feedBytes(), po, TypedOptions.defaults().withChunk(4, 1L << 20));
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        ParquetReadback.Result rb = ParquetReadback.read(out, null);
        assertEquals(3, rb.rowGroups());
        Support.keep(out, "corpus-rowgroups-" + codec + ".parquet");
        assertEquals(TypedCorpus.expected(), Support.text(ParquetReadback.lines(out)));
        PyArrowReadback.Result py = PyArrowReadback.read(out);
        assertEquals(TypedCorpus.expected(), py.text());
    }

    /**
     * Byte determinism of STAGED files: the same rows and options give the same bytes for chunk sizes 1/7/1,000/8,192,
     * with one row group and with 24 byte-driven row groups (the latter observed with Hardwood 1.1.0.CR1, not a
     * documented Hardwood guarantee); the canonical content is identical in every case.
     */
    @Test
    void bytesAreDeterministicAcrossChunkings(@TempDir Path dir) throws Exception {
        byte[] xml = ParquetVolumeTest.feed(3000, new java.util.Random(11));
        java.util.Set<String> single = new java.util.HashSet<>();
        java.util.Set<String> small = new java.util.HashSet<>();
        java.util.Set<String> typed = new java.util.HashSet<>();
        for (int rows : new int[] {1, 7, 1000, 8192}) {
            Path a = dir.resolve("one-" + rows + ".parquet");
            assertTrue(Support.staged(a, xml, ParquetOptions.defaults(), TypedOptions.defaults().withChunk(rows, 8L << 20)).committed());
            single.add(ParquetTypedSink.fileDigest(a));
            Path b = dir.resolve("small-" + rows + ".parquet");
            assertTrue(Support.staged(b, xml, ParquetOptions.defaults().withRowGroupTarget(64L << 10, 1L << 20), TypedOptions.defaults()
                    .withChunk(rows, 8L << 20)).committed());
            small.add(ParquetTypedSink.fileDigest(b));
            typed.add(ParquetReadback.read(a, null).typedSha256());
            typed.add(ParquetReadback.read(b, null).typedSha256());
            System.out.println("determinism: chunkRows=" + rows + " smallTargetRowGroups=" + ParquetReadback.read(b, null).rowGroups());
        }
        assertEquals(1, single.size(), "one row group: identical bytes for every chunking");
        assertEquals(1, typed.size(), "identical content for every chunking and row-group target");
        System.out.println("determinism: distinct files under a 64 KiB row-group target across chunkings = " + small.size());
        // observed with Hardwood 1.1.0.CR1 (its slices are cut down to single records at a row-group boundary); a
        // failure here after a Hardwood upgrade means byte identity across chunkings no longer holds (content still must)
        assertEquals(1, small.size(), "byte-driven row-group cuts: identical bytes for every chunking (observed)");
    }

    /** A document without records is a valid Parquet file with zero rows and the full schema. */
    @Test
    void emptyDocumentIsAValidEmptyFile(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("empty.parquet");
        TypedReport r = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes("<feed/>".getBytes(StandardCharsets.UTF_8)),
                TypedCorpus.schema(), ParquetTypedSink.file(out, ParquetOptions.defaults()), PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        ParquetReadback.Result rb = ParquetReadback.read(out, null);
        assertEquals(0, rb.rows());
        assertEquals(0, rb.footerRows());
        assertEquals(CORPUS_COLUMNS, rb.columns());
        PyArrowReadback.Result py = PyArrowReadback.read(out);
        assertEquals("# rows=0 schema=" + PYARROW_SCHEMA, py.header());
        assertEquals(List.of(), py.rows());
    }
}
