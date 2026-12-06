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
package io.github.xmlith.pipeline.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Property tests of the typed conversion and batch surfaces against independent oracles: decimals by
 * definition (exact digits, explicit rounding, precision), timestamps by exact {@link BigInteger} arithmetic (unit
 * floor, exactness, INT64 range), doubles by raw bits, strings and presence by construction; random chunk sizes must not
 * change the canonical output. Quick by default (a few hundred documents); timed with {@code -Dxmlith.fuzzSeconds=N},
 * summary in {@code target/fuzz/typed-property.txt}.
 */
class TypedPropertyTest {
    static final XmlEngine E = XmlEngine.secure();
    static final RoundingMode[] MODES = {null, RoundingMode.HALF_EVEN, RoundingMode.HALF_UP, RoundingMode.DOWN, RoundingMode.UP,
        RoundingMode.FLOOR, RoundingMode.CEILING};
    static final String[] STRINGS = {"", " ", "\t x \t", "é", "é", "😀", "中文", "a&amp;b", "<![CDATA[<>]]>", "Ωmega"};

    @Test
    void randomDocumentsMatchTheOracles() throws Exception {
        long seconds = Long.getLong("xmlith.fuzzSeconds", 0);
        long deadline = System.nanoTime() + seconds * 1_000_000_000L;
        long seed = Long.getLong("xmlith.fuzzSeed", 7065);
        SplittableRandom r = new SplittableRandom(seed);
        long docs = 0;
        long rows = 0;
        long errors = 0;
        do {
            long[] res = oneDocument(r.split());
            docs++;
            rows += res[0];
            errors += res[1];
        } while (seconds > 0 ? System.nanoTime() < deadline : docs < 300);
        Path d = Path.of("target", "fuzz");
        Files.createDirectories(d);
        Files.writeString(d.resolve("typed-property.txt"), "target=typedProperty seed=" + seed + " documents=" + docs + " rows=" + rows
                + " conversionErrors=" + errors + " failures=0\n");
    }

    /** Returns {rows, expected conversion errors}. */
    static long[] oneDocument(SplittableRandom r) {
        int p = 1 + r.nextInt(76);
        int s = r.nextInt(p + 1);
        RoundingMode mode = MODES[r.nextInt(MODES.length)];
        TimestampUnit unit = TimestampUnit.values()[r.nextInt(3)];
        boolean truncate = r.nextBoolean();
        TransformPlan plan = Transform.records("/feed/r", TypedCorpus.NS).required("id", "@id", FieldType.LONG)
                .field(FieldSpec.of("s", "s", FieldType.STRING).nillable()).field("d", "d", FieldType.DECIMAL).field("f", "f", FieldType.DOUBLE)
                .field("ts", "ts", FieldType.DATE_TIME).field("ot", "ot", FieldType.OFFSET_DATE_TIME).toSink();
        TypedMapping m = TypedMapping.of(plan).presenceColumn("s").decimal("d", p, s, mode).timestamps(unit).offsets(OffsetPolicy.INSTANT_WITH_OFFSET);
        if (truncate) {
            m.allowTemporalTruncation();
        }
        BatchSchema schema = m.build();
        int n = 1 + r.nextInt(40);
        StringBuilder xml = new StringBuilder("<feed xmlns:xsi='" + TypedCorpus.XSI + "'>");
        StringBuilder expected = new StringBuilder();
        long errors = 0;
        for (int i = 0; i < n; i++) {
            StringBuilder cells = new StringBuilder("V" + i);
            xml.append("<r id='").append(i).append("'>");
            boolean bad = false;
            // s: missing / nil / value (incl. empty and whitespace-only)
            int k = r.nextInt(4);
            if (k == 0) {
                cells.append(";N;V0");
            } else if (k == 1) {
                xml.append("<s xsi:nil='true'/>");
                cells.append(";N;V1");
            } else {
                String v = STRINGS[r.nextInt(STRINGS.length)];
                xml.append("<s>").append(v).append("</s>");
                String text = v.replace("&amp;", "&").replace("<![CDATA[<>]]>", "<>");
                cells.append(";V").append(HexFormat.of().formatHex(text.getBytes(StandardCharsets.UTF_8))).append(text.isEmpty() ? ";V2" : ";V3");
            }
            // d: random exact decimal
            if (r.nextInt(5) == 0) {
                cells.append(";N");
            } else {
                BigDecimal v = r.nextBoolean()
                        // mostly representable: at most p digits, at most s fraction digits
                        ? new BigDecimal(new BigInteger(1 + r.nextInt((int) Math.ceil(p * 3.32)), new java.util.Random(r.nextLong()))
                                .mod(BigInteger.TEN.pow(p)).multiply(BigInteger.valueOf(r.nextBoolean() ? 1 : -1)), r.nextInt(s + 1))
                        // anything: overflow, inexact scale, rounding carries
                        : new BigDecimal(new BigInteger(1 + r.nextInt(260), new java.util.Random(r.nextLong())).multiply(BigInteger
                                .valueOf(r.nextBoolean() ? 1 : -1)), r.nextInt(30));
                xml.append("<d>").append(v.toPlainString()).append("</d>");
                String c = decimalOracle(v, p, s, mode);
                bad |= c == null;
                cells.append(";").append(c);
            }
            // f: random bits (finite, subnormal, specials)
            double f = switch (r.nextInt(6)) {
                case 0 -> Double.NaN;
                case 1 -> r.nextBoolean() ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
                case 2 -> r.nextBoolean() ? 0.0 : -0.0;
                default -> Double.longBitsToDouble(r.nextLong() & 0x7fefffffffffffffL | (r.nextBoolean() ? Long.MIN_VALUE : 0));
            };
            String fl = Double.isNaN(f) ? "NaN" : Double.isInfinite(f) ? (f > 0 ? "INF" : "-INF") : Double.toString(f);
            xml.append("<f>").append(fl).append("</f>");
            cells.append(";V").append(String.format("%016x", Double.doubleToRawLongBits(Double.isNaN(f) ? Double.NaN : f)));
            // ts and ot: random instants in years 0001-9999 with nanosecond fractions
            long sec = r.nextLong(LocalDateTime.of(1, 1, 1, 0, 0).toEpochSecond(ZoneOffset.UTC), LocalDateTime.of(9999, 12, 31, 23, 59, 59)
                    .toEpochSecond(ZoneOffset.UTC));
            int nano = switch (r.nextInt(4)) {
                case 0 -> 0;
                case 1 -> r.nextInt(1000) * 1_000_000;
                case 2 -> r.nextInt(1_000_000) * 1000;
                default -> r.nextInt(1_000_000_000);
            };
            LocalDateTime ldt = LocalDateTime.ofEpochSecond(sec, nano, ZoneOffset.UTC);
            String lex = String.format("%04d-%02d-%02dT%02d:%02d:%02d", ldt.getYear(), ldt.getMonthValue(), ldt.getDayOfMonth(), ldt.getHour(),
                    ldt.getMinute(), ldt.getSecond()) + (nano == 0 ? "" : String.format(".%09d", nano));
            xml.append("<ts>").append(lex).append("</ts>");
            String tc = timeOracle(sec, nano, unit, truncate);
            bad |= tc == null;
            cells.append(";").append(tc);
            int offset = (r.nextInt(57) - 28) * 1800;
            OffsetDateTime odt = OffsetDateTime.of(ldt, ZoneOffset.ofTotalSeconds(offset));
            xml.append("<ot>").append(lex).append(odt.getOffset().getId()).append("</ot>");
            String oc = timeOracle(odt.toEpochSecond(), nano, unit, truncate);
            bad |= oc == null;
            cells.append(";").append(oc).append(";V").append(offset);
            xml.append("</r>");
            if (bad) {
                errors++;
            } else {
                expected.append(cells).append('\n');
            }
        }
        xml.append("</feed>");
        // one random chunking and the single-chunk run must both equal the oracle
        for (TypedOptions t : List.of(TypedOptions.defaults().rejectingRecords(), TypedOptions.defaults().rejectingRecords()
                .withChunk(1 + r.nextInt(5), 4096))) {
            StringBuilder got = new StringBuilder();
            TypedDigest enc = new TypedDigest();
            TypedReport rep = Pipeline.runTyped(E, plan, XmlSource.bytes(xml.toString().getBytes(StandardCharsets.UTF_8)), schema,
                    new TypedSemanticTest.CaptureSink(b -> {
                        for (int i = 0; i < b.rows(); i++) {
                            got.append(enc.row(b, i).pendingLine()).append('\n');
                        }
                    }), PipelineOptions.staged(), t);
            assertTrue(rep.committed(), schema + ": " + rep.transform().failure());
            assertEquals(expected.toString(), got.toString(), "p=" + p + " s=" + s + " mode=" + mode + " unit=" + unit + " truncate="
                    + truncate + "\n" + xml);
            assertEquals(errors, rep.rejected());
        }
        return new long[] {n, errors};
    }

    /** Decimal oracle by definition: null when the value cannot be represented exactly (or after the declared rounding). */
    static String decimalOracle(BigDecimal v, int p, int s, RoundingMode mode) {
        BigDecimal x;
        if (v.scale() <= s) {
            x = v.setScale(s);
        } else {
            BigDecimal exact = v.setScale(s, RoundingMode.DOWN);
            if (exact.compareTo(v) != 0 && mode == null) {
                return null;
            }
            x = mode == null ? exact : v.setScale(s, mode);
        }
        if (x.unscaledValue().abs().compareTo(BigInteger.TEN.pow(p)) >= 0) {
            return null;
        }
        return "V" + x.unscaledValue();
    }

    /** Timestamp oracle by exact integer arithmetic: floor((seconds·10⁹ + nanos) / nanosPerUnit), exact and in INT64. */
    static String timeOracle(long sec, int nano, TimestampUnit u, boolean truncate) {
        BigInteger total = BigInteger.valueOf(sec).multiply(BigInteger.valueOf(1_000_000_000L)).add(BigInteger.valueOf(nano));
        BigInteger[] qr = total.divideAndRemainder(BigInteger.valueOf(u.nanosPerUnit()));
        BigInteger q = qr[0];
        if (qr[1].signum() != 0) {
            if (!truncate) {
                return null;
            }
            if (qr[1].signum() < 0) {
                q = q.subtract(BigInteger.ONE); // floor
            }
        }
        if (q.bitLength() > 63) {
            return null;
        }
        return "V" + q;
    }
}
