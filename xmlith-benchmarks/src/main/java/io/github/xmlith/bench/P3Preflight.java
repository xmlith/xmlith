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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import javax.xml.stream.XMLInputFactory;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.testkit.MiniJson;

/**
 * P3 correctness preflight (protocol P3-v1, docs/performance/methodology.md). Before any timing:
 * <ol>
 * <li>every P3 row - JDK/WOODSTOX/AALTO hand StAX, NATIVE projection, NATIVE without pushdown and the frozen
 *     StAX consumer over the native StAX adapter - produces the same typed result (records, accepted records
 *     under the filter, id hash, exact amount sum, text hash) on each frozen fixture, for 3-of-20 and 20-of-20;</li>
 * <li>each engine's P3 consumers run over C03 records with malformed <em>unprojected</em> content and
 *     malformed trailing input; engines that accept such input are classified (kept in the gate as references,
 *     which is conservative for the native engine; additionally reported in a strict-equivalence comparison).
 *     The native engine must reject every case.</li>
 * </ol>
 * Usage: {@code P3Preflight <out-dir> <fixture>...}; writes {@code preflight-p3.json}; exit 1 on failure.
 */
public final class P3Preflight {
    public static final List<String> FIXTURES = List.of("C03-10M", "C03-100M");
    public static final List<String> CONTENDERS = List.of("JDK", "WOODSTOX", "AALTO");

    /** Malformed unprojected content (inside the Memo of record 2) and malformed trailing input. */
    static Map<String, byte[]> malformedCases(byte[] fixture) {
        String head = new String(fixture, 0, Math.min(fixture.length, 8192), StandardCharsets.UTF_8);
        int end1 = head.indexOf("</t:Transaction>") + "</t:Transaction>".length();
        int end2 = head.indexOf("</t:Transaction>", end1) + "</t:Transaction>".length();
        String two = head.substring(0, end2);
        int m0 = two.indexOf("<t:Memo>", end1) + "<t:Memo>".length();
        int m1 = two.indexOf("</t:Memo>", m0);
        Map<String, byte[]> c = new LinkedHashMap<>();
        byte[][] bad = {{(byte) 0xC0, (byte) 0xAF}, {(byte) 0xED, (byte) 0xA0, (byte) 0x80}, {(byte) 0x80},
            "&#1;".getBytes(StandardCharsets.UTF_8), "&undefined;".getBytes(StandardCharsets.UTF_8),
            "a<b".getBytes(StandardCharsets.UTF_8), "]]>".getBytes(StandardCharsets.UTF_8)};
        String[] names = {"memo-overlong-utf8", "memo-encoded-surrogate", "memo-lone-continuation", "memo-illegal-char-ref",
            "memo-undefined-entity", "memo-raw-lt", "memo-cdata-end"};
        for (int i = 0; i < bad.length; i++) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.writeBytes(two.substring(0, m0).getBytes(StandardCharsets.UTF_8));
            o.writeBytes(bad[i]);
            o.writeBytes((two.substring(m1) + "\n</t:Transactions>\n").getBytes(StandardCharsets.UTF_8));
            c.put(names[i], o.toByteArray());
        }
        c.put("trailing-element", (two + "\n</t:Transactions>\n<t:Transaction/>").getBytes(StandardCharsets.UTF_8));
        c.put("trailing-text", (two + "\n</t:Transactions>\ntext").getBytes(StandardCharsets.UTF_8));
        c.put("unclosed-root", (two + "\n").getBytes(StandardCharsets.UTF_8));
        return c;
    }

    static boolean rejects(Callable<?> run) {
        try {
            run.call();
            return false;
        } catch (Exception | StackOverflowError e) {
            return true;
        }
    }

    /** Row id -> callable for one workload ("3of20" / "20of20") on {@code xml}. */
    static Map<String, Callable<Projections.Result>> rows(String workload, byte[] xml) {
        Map<String, Callable<Projections.Result>> m = new LinkedHashMap<>();
        XmlEngine nat = XmlEngine.secure();
        for (String c : CONTENDERS) {
            StaxEngine s = StaxEngine.valueOf(c);
            XMLInputFactory f = s.newFactory();
            m.put(c, workload.equals("3of20") ? () -> Projections.threeOfTwenty(s, f, xml) : () -> Projections.twentyOfTwenty(s, f, xml));
        }
        if (workload.equals("3of20")) {
            m.put("NATIVE", () -> NativeProjections.threeOfTwenty(nat, xml));
            m.put("NATIVE-NO-PUSHDOWN", () -> NativeProjections.threeOfTwentyNoPushdown(nat, xml));
            XMLInputFactory adapter = StaxEngine.configure(new io.github.xmlith.stax.XmlEngineInputFactory());
            m.put("NATIVE-STAX-ADAPTER", () -> Projections.threeOfTwenty(StaxEngine.JDK, adapter, xml));
        } else {
            m.put("NATIVE", () -> NativeProjections.twentyOfTwenty(nat, xml));
        }
        return m;
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        Files.createDirectories(out);
        List<String> fixtures = args.length > 1 ? List.of(args).subList(1, args.length) : FIXTURES;
        boolean ok = true;
        List<String> eq = new ArrayList<>();
        for (String fx : fixtures) {
            byte[] xml = Fixtures.load(fx); // verified against the frozen manifest SHA-256
            for (String w : List.of("3of20", "20of20")) {
                Projections.Result ref = null;
                for (var e : rows(w, xml).entrySet()) {
                    String status;
                    try {
                        Projections.Result r = e.getValue().call();
                        if (ref == null) {
                            ref = r;
                        }
                        status = r.equals(ref) && r.amountSum.compareTo(ref.amountSum) == 0 ? "EQUAL" : "MISMATCH: " + r + " vs " + ref;
                        if (r.records == 0) {
                            status = "MISMATCH: no records";
                        }
                    } catch (Exception x) {
                        status = "FAILED: " + x;
                    }
                    ok &= status.equals("EQUAL");
                    eq.add(String.format(Locale.ROOT, "{\"fixture\": \"%s\", \"workload\": \"%s\", \"row\": \"%s\", \"status\": %s, \"reference\": %s}",
                            fx, w, e.getKey(), MiniJson.quote(status), MiniJson.quote(String.valueOf(ref))));
                    System.out.printf(Locale.ROOT, "p3-preflight %-9s %-6s %-20s %s%n", fx, w, e.getKey(), status);
                }
            }
        }
        Map<String, byte[]> cases = malformedCases(Fixtures.load(fixtures.get(0)));
        List<String> mal = new ArrayList<>();
        for (String w : List.of("3of20", "20of20")) {
            Map<String, List<String>> accepted = new LinkedHashMap<>();
            for (var c : cases.entrySet()) {
                for (var e : rows(w, c.getValue()).entrySet()) {
                    if (!rejects(e.getValue())) {
                        accepted.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(c.getKey());
                    }
                }
            }
            for (String row : rows(w, new byte[0]).keySet()) {
                List<String> a = accepted.getOrDefault(row, List.of());
                if (row.startsWith("NATIVE") && !a.isEmpty()) {
                    ok = false;
                }
                mal.add(String.format(Locale.ROOT, "{\"workload\": \"%s\", \"row\": \"%s\", \"cases\": %d, \"validates\": %s, \"acceptedMalformed\": %s}",
                        w, row, cases.size(), a.isEmpty(), list(a)));
                System.out.printf(Locale.ROOT, "p3-preflight malformed %-6s %-20s %s%n", w, row, a.isEmpty() ? "rejects all" : "ACCEPTS " + a);
            }
        }
        String json = "{\n  \"preflightVersion\": \"P3-v1\",\n  \"equivalence\": [\n    " + String.join(",\n    ", eq)
                + "\n  ],\n  \"malformed\": [\n    " + String.join(",\n    ", mal) + "\n  ],\n  \"passed\": " + ok + "\n}\n";
        Files.writeString(out.resolve("preflight-p3.json"), json);
        System.out.println("p3-preflight " + (ok ? "PASSED" : "FAILED") + ": " + out.resolve("preflight-p3.json"));
        if (!ok) {
            System.exit(1);
        }
    }

    private static String list(List<String> l) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) {
            sb.append(i == 0 ? "" : ", ").append(MiniJson.quote(l.get(i)));
        }
        return sb.append(']').toString();
    }
}
