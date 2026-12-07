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

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.SplittableRandom;

/**
 * Deterministic generator of the P10 dataset {@code C10} (P10-v1, generator v1, seed 10): records with the corpus column
 * set and the corpus mapping (values always representable: decimals within DECIMAL(20,4)/(10,2) and 38 digits,
 * timestamps with microsecond precision, finite doubles); about 10 % of optional values missing, 2 % nil on {@code s},
 * 1 % empty strings, multilingual text. {@code main(path, records)} writes the file and prints its SHA-256.
 */
public final class TypedFeedGenerator {
    public static final int VERSION = 1;
    public static final long SEED = 10;
    static final String[] WORDS = {"alpha", "beta", "gamma", "δέλτα", "εψιλον", "中文", "日本語", "한국어", "émigré", "naïve", "😀", "á",
        "Москва", "عربى", "hello world", "x&amp;y", "1 < 2"};

    private TypedFeedGenerator() {
    }

    public static String generate(Path out, long records) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        SplittableRandom r = new SplittableRandom(SEED);
        try (Writer w = new BufferedWriter(new OutputStreamWriter(new DigestOutputStream(Files.newOutputStream(out), md),
                StandardCharsets.UTF_8), 1 << 16)) {
            w.write("<?xml version='1.0' encoding='UTF-8'?>\n<feed xmlns:xsi='" + TypedCorpus.XSI + "'>\n");
            StringBuilder b = new StringBuilder(512);
            for (long i = 0; i < records; i++) {
                b.setLength(0);
                b.append("<r id='").append(i).append("'>");
                int k = r.nextInt(100);
                if (k < 2) {
                    b.append("<s xsi:nil='true'/>");
                } else if (k < 3) {
                    b.append("<s></s>");
                } else if (k < 12) {
                    // missing
                } else {
                    b.append("<s>").append(text(r)).append("</s>");
                }
                if (opt(r)) {
                    b.append("<s2>").append(text(r)).append("</s2>");
                }
                if (opt(r)) {
                    b.append("<i>").append(r.nextInt()).append("</i>");
                }
                if (opt(r)) {
                    b.append("<l>").append(r.nextLong()).append("</l>");
                }
                if (opt(r)) {
                    b.append("<bi>").append(new BigInteger(126, new java.util.Random(r.nextLong())).subtract(BigInteger.ONE.shiftLeft(125)))
                            .append("</bi>");
                }
                if (opt(r)) {
                    b.append("<d>").append(BigDecimal.valueOf(r.nextLong() % 10_000_000_000_000_000L, r.nextInt(5)).toPlainString()).append("</d>");
                }
                if (opt(r)) {
                    b.append("<dr>").append(BigDecimal.valueOf(r.nextLong() % 10_000_000_000L, 2).toPlainString()).append("</dr>");
                }
                if (opt(r)) {
                    b.append("<dt>").append(BigDecimal.valueOf(r.nextLong(), r.nextInt(10)).toPlainString()).append("</dt>");
                }
                // StrictMath: Math.pow may differ by one ulp between platforms (x86 intrinsic), which would change the bytes
                if (opt(r)) {
                    b.append("<f>").append((r.nextDouble() - 0.5) * StrictMath.pow(10, r.nextInt(-20, 20))).append("</f>");
                }
                if (opt(r)) {
                    b.append("<b>").append(r.nextBoolean()).append("</b>");
                }
                long sec = r.nextLong(-2_208_988_800L, 4_102_444_800L); // 1900-01-01 .. 2100-01-01
                int micros = r.nextInt(1_000_000);
                java.time.LocalDateTime t = java.time.LocalDateTime.ofEpochSecond(sec, micros * 1000, java.time.ZoneOffset.UTC);
                String lex = String.format("%04d-%02d-%02dT%02d:%02d:%02d.%06d", t.getYear(), t.getMonthValue(), t.getDayOfMonth(), t.getHour(),
                        t.getMinute(), t.getSecond(), micros);
                if (opt(r)) {
                    b.append("<dd>").append(lex, 0, 10).append("</dd>");
                }
                if (opt(r)) {
                    b.append("<ts>").append(lex).append("</ts>");
                }
                if (opt(r)) {
                    int off = (r.nextInt(57) - 28) * 1800;
                    b.append("<ot>").append(lex).append(java.time.ZoneOffset.ofTotalSeconds(off).getId()).append("</ot>");
                }
                if (r.nextInt(2) == 0) {
                    b.append("<df>").append(r.nextInt(1000)).append("</df>");
                }
                b.append("</r>\n");
                w.write(b.toString());
            }
            w.write("</feed>\n");
        }
        return HexFormat.of().formatHex(md.digest());
    }

    static boolean opt(SplittableRandom r) {
        return r.nextInt(10) != 0;
    }

    static String text(SplittableRandom r) {
        int n = 1 + r.nextInt(4);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append(i == 0 ? "" : " ").append(WORDS[r.nextInt(WORDS.length)].replace("<", "&lt;"));
        }
        return b.toString();
    }

    public static void main(String[] a) throws IOException {
        System.out.println(generate(Path.of(a[0]), Long.parseLong(a[1])) + "  " + a[0]);
    }
}
