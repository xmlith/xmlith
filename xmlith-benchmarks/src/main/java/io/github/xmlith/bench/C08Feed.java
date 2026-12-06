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
package io.github.xmlith.bench;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.SplittableRandom;

/**
 * C08 v1 record feed generator (P789-v1, seed 8008): {@code <f:feed xmlns:f="urn:example:feed">} of
 * {@code <f:rec id seq>} records with 24 fields (8 strings with non-ASCII and escapes, 6 integers, 5 decimals of scale
 * 2–6, 2 dates, 1 dateTime, 2 booleans), valid against {@code p789/feed.xsd}. Streams to disk; writes
 * {@code <file>.sha256} and {@code <file>.records}. Deterministic for a given target size.
 *
 * <pre>java -cp benchmarks.jar io.github.xmlith.bench.C08Feed out.xml 1073741824</pre>
 */
public final class C08Feed {
    public static final String NS = "urn:example:feed";
    static final String[] WORDS = {"alpha", "beta", "gamma", "délta", "ε-psilon", "zeta", "eta", "théta", "iota", "kappa", "lambda",
        "mu", "nu", "xi", "omicron", "pi", "rho", "sigma", "tau", "upsilon", "phi", "chi", "psi", "omega", "中文", "naïve", "&amp;",
        "&lt;tag&gt;", "café", "Ünïcode"};

    private C08Feed() {
    }

    public static void main(String[] a) throws Exception {
        Path out = Path.of(a[0]);
        long target = Long.parseLong(a[1]);
        long[] r = generate(out, target);
        System.out.println(out + " bytes=" + r[0] + " records=" + r[1]);
    }

    /** Generates the feed; returns {bytes, records}. */
    public static long[] generate(Path out, long targetBytes) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        long records = 0;
        long bytes;
        try (CountingOut co = new CountingOut(new DigestOutputStream(new BufferedOutputStream(Files.newOutputStream(out), 1 << 20), md))) {
            StringBuilder b = new StringBuilder(2048);
            SplittableRandom rnd = new SplittableRandom(8008);
            write(co, b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<f:feed xmlns:f=\"").append(NS).append("\">\n"));
            String tail = "</f:feed>\n";
            StringBuilder offsets = new StringBuilder();
            long lastStart = -1;
            while (co.n + tail.length() < targetBytes) {
                lastStart = co.n + 2; // "  <f:rec"
                if (records % 1_000_000 == 0) {
                    offsets.append(records).append(' ').append(lastStart).append('\n');
                }
                record(b, rnd, records++);
                write(co, b);
            }
            offsets.append(records - 1).append(' ').append(lastStart).append('\n');
            Files.writeString(Path.of(out + ".offsets"), offsets.toString());
            write(co, b.append(tail));
            bytes = co.n;
        }
        Files.writeString(Path.of(out + ".sha256"), HexFormat.of().formatHex(md.digest()) + "  " + out.getFileName() + "\n");
        Files.writeString(Path.of(out + ".records"), records + "\n");
        return new long[] {bytes, records};
    }

    static void record(StringBuilder b, SplittableRandom r, long i) {
        b.append("  <f:rec id=\"").append(1_000_000_000L + i).append("\" seq=\"").append(i).append("\">");
        for (int k = 1; k <= 8; k++) {
            b.append("<f:s").append(k).append('>');
            int words = 1 + r.nextInt(4);
            for (int w = 0; w < words; w++) {
                b.append(w == 0 ? "" : " ").append(WORDS[r.nextInt(WORDS.length)]);
            }
            b.append("</f:s").append(k).append('>');
        }
        long[] ints = {r.nextLong(), r.nextLong(1L << 40), r.nextInt(), r.nextInt(100_000), -r.nextLong(1L << 50), r.nextInt(1000)};
        for (int k = 0; k < 6; k++) {
            b.append("<f:i").append(k + 1).append('>').append(ints[k]).append("</f:i").append(k + 1).append('>');
        }
        for (int k = 1; k <= 5; k++) {
            int scale = 2 + (k - 1) % 5;
            long unscaled = r.nextLong(1_000_000_000_000L) - 500_000_000_000L;
            b.append("<f:d").append(k).append('>').append(java.math.BigDecimal.valueOf(unscaled, scale).toPlainString()).append("</f:d")
                    .append(k).append('>');
        }
        for (int k = 1; k <= 2; k++) {
            b.append("<f:date").append(k).append('>').append(java.time.LocalDate.ofEpochDay(r.nextInt(30_000))).append("</f:date").append(k)
                    .append('>');
        }
        b.append("<f:ts>").append(java.time.Instant.ofEpochSecond(1_600_000_000L + r.nextInt(100_000_000))).append("</f:ts>");
        b.append("<f:active>").append(r.nextInt(10) < 7).append("</f:active>");
        b.append("<f:flag>").append(r.nextBoolean() ? '1' : '0').append("</f:flag>");
        b.append("</f:rec>\n");
    }

    private static void write(CountingOut o, StringBuilder b) throws IOException {
        o.write(b.toString().getBytes(StandardCharsets.UTF_8));
        b.setLength(0);
    }

    /** The P789-v1 schema bytes. */
    public static byte[] schema() {
        try (InputStream in = C08Feed.class.getResourceAsStream("/p789/feed.xsd")) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static final class CountingOut extends java.io.FilterOutputStream {
        long n;

        CountingOut(OutputStream o) {
            super(o);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            n += len;
        }
    }
}
