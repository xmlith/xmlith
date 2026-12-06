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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * Correctness preflight run before any timing (docs/performance/methodology.md).
 *
 * <ol>
 *   <li>Semantic equivalence: every engine's canonical event digest of every requested fixture
 *       equals the frozen manifest digest.</li>
 *   <li>Unread-value validation: for every consumer mode, every engine must reject documents whose
 *       only defect lies in a value the consumer never reads (lazy providers may skip it). A
 *       contender that accepts such a document in a mode is <em>not semantically equivalent</em> in
 *       that mode; the report marks those comparisons N/A. The native engine must reject all.</li>
 * </ol>
 *
 * <p>Usage: {@code Preflight <out-dir> <fixture>...}. Writes {@code preflight.json}; exit status 1
 * if any digest differs or the native engine accepts a malformed document.
 */
public final class Preflight {
    private Preflight() {
    }

    /** Malformed documents whose defect sits in a value (attribute, text, CDATA, comment, PI). */
    public static final Map<String, String> MALFORMED_UNREAD = new LinkedHashMap<>();

    static {
        MALFORMED_UNREAD.put("attr-invalid-charref", "<r><e a='x&#0;y'/></r>");
        MALFORMED_UNREAD.put("attr-undefined-entity", "<r><e a='&undef;'/></r>");
        MALFORMED_UNREAD.put("attr-lt", "<r><e a='a<b'/></r>");
        MALFORMED_UNREAD.put("attr-control-char", "<r><e a='a\u0001b'/></r>");
        MALFORMED_UNREAD.put("text-invalid-charref", "<r><e>x&#xFFFE;y</e></r>");
        MALFORMED_UNREAD.put("text-undefined-entity", "<r><e>x&undef;y</e></r>");
        MALFORMED_UNREAD.put("text-unterminated-ref", "<r><e>x&amp y</e></r>");
        MALFORMED_UNREAD.put("text-control-char", "<r><e>x\u0002y</e></r>");
        MALFORMED_UNREAD.put("text-cdata-end", "<r><e>x]]>y</e></r>");
        MALFORMED_UNREAD.put("comment-double-hyphen", "<r><!-- a -- b --><e/></r>");
        MALFORMED_UNREAD.put("comment-control-char", "<r><!-- a\u0003b --><e/></r>");
        MALFORMED_UNREAD.put("cdata-control-char", "<r><![CDATA[a\u0004b]]></r>");
        MALFORMED_UNREAD.put("pi-control-char", "<r><?p a\u0005b?></r>");
    }

    /** Same defects as raw bytes: malformed UTF-8 inside unread values. */
    public static final Map<String, byte[]> MALFORMED_UNREAD_BYTES = new LinkedHashMap<>();

    static {
        MALFORMED_UNREAD_BYTES.put("text-bad-utf8", bytes("<r><e>x", new byte[] {(byte) 0xC3, 0x28}, "y</e></r>"));
        MALFORMED_UNREAD_BYTES.put("attr-bad-utf8", bytes("<r><e a='x", new byte[] {(byte) 0xE2, (byte) 0x82}, "'/></r>"));
        MALFORMED_UNREAD_BYTES.put("text-overlong-utf8", bytes("<r><e>x", new byte[] {(byte) 0xC0, (byte) 0xAF}, "</e></r>"));
        MALFORMED_UNREAD_BYTES.put("text-surrogate-utf8",
                bytes("<r><e>", new byte[] {(byte) 0xED, (byte) 0xA0, (byte) 0x80}, "</e></r>"));
    }

    private static byte[] bytes(String a, byte[] mid, String b) {
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[x.length + mid.length + y.length];
        System.arraycopy(x, 0, out, 0, x.length);
        System.arraycopy(mid, 0, out, x.length, mid.length);
        System.arraycopy(y, 0, out, x.length + mid.length, y.length);
        return out;
    }

    /** Consumer modes used by the timed benchmarks. */
    public static final List<String> MODES = List.of("rawEvents", "structureOnly", "rawEventsStrings");

    /** Returns true if the engine rejects (throws on) the document in the given consumer mode. */
    public static boolean rejects(String engine, String mode, byte[] doc) {
        try {
            if (engine.equals("NATIVE")) {
                XmlEngine e = XmlEngine.secure();
                switch (mode) {
                    case "rawEvents" -> NativeConsumers.rawEvents(e.open(XmlSource.bytes(doc)));
                    case "structureOnly" -> NativeConsumers.structureOnly(e.open(XmlSource.bytes(doc)));
                    case "rawEventsStrings" -> NativeConsumers.rawEventsStrings(e.open(XmlSource.bytes(doc)));
                    default -> throw new IllegalArgumentException(mode);
                }
            } else {
                StaxEngine s = StaxEngine.valueOf(engine);
                XMLInputFactory f = s.newFactory();
                XMLStreamReader r = s.open(f, doc);
                switch (mode) {
                    case "rawEvents" -> LightConsumers.rawEvents(r);
                    case "structureOnly" -> LightConsumers.structureOnly(r);
                    case "rawEventsStrings" -> B01Strings.staxStrings(r);
                    default -> throw new IllegalArgumentException(mode);
                }
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    public static final List<String> ENGINES = List.of("NATIVE", "JDK", "WOODSTOX", "AALTO");

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: Preflight <out-dir> <fixture>...");
            System.exit(2);
        }
        Path out = Path.of(args[0]);
        Files.createDirectories(out);
        boolean ok = true;
        StringBuilder json = new StringBuilder("{\n  \"preflightVersion\": 1,\n  \"digests\": [");
        List<String> digestLines = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            String fx = args[i];
            byte[] xml = Fixtures.load(fx);
            for (String engine : ENGINES) {
                String status;
                try {
                    if (engine.equals("NATIVE")) {
                        Digests.verifyNative(XmlEngine.secure(), fx, xml);
                    } else {
                        Digests.verifyStax(StaxEngine.valueOf(engine), fx, xml);
                    }
                    status = "EQUAL";
                } catch (Throwable t) {
                    status = "MISMATCH: " + t.getMessage();
                    ok = false;
                }
                digestLines.add(String.format(Locale.ROOT, "{\"fixture\": \"%s\", \"engine\": \"%s\", \"status\": %s}", fx,
                        engine, io.github.xmlith.testkit.MiniJson.quote(status)));
            }
        }
        json.append(digestLines.isEmpty() ? "" : "\n    " + String.join(",\n    ", digestLines) + "\n  ").append("],\n");
        json.append("  \"unreadValueValidation\": [");
        List<String> lines = new ArrayList<>();
        Map<String, byte[]> cases = new LinkedHashMap<>();
        MALFORMED_UNREAD.forEach((k, v) -> cases.put(k, v.getBytes(StandardCharsets.UTF_8)));
        cases.putAll(MALFORMED_UNREAD_BYTES);
        for (String engine : ENGINES) {
            for (String mode : MODES) {
                List<String> accepted = new ArrayList<>();
                for (var c : cases.entrySet()) {
                    if (!rejects(engine, mode, c.getValue())) {
                        accepted.add(c.getKey());
                    }
                }
                if (engine.equals("NATIVE") && !accepted.isEmpty()) {
                    ok = false;
                }
                lines.add(String.format(Locale.ROOT,
                        "{\"engine\": \"%s\", \"mode\": \"%s\", \"cases\": %d, \"validatesUnread\": %s, \"acceptedMalformed\": %s}",
                        engine, mode, cases.size(), accepted.isEmpty(), quoteList(accepted)));
                System.out.printf(Locale.ROOT, "preflight %-9s %-17s %s%n", engine, mode,
                        accepted.isEmpty() ? "rejects all malformed-unread cases" : "ACCEPTS " + accepted);
            }
        }
        json.append("\n    ").append(String.join(",\n    ", lines)).append("\n  ],\n");
        json.append("  \"passed\": ").append(ok).append("\n}\n");
        Files.writeString(out.resolve("preflight.json"), json.toString());
        System.out.println("preflight " + (ok ? "PASSED" : "FAILED") + ": " + out.resolve("preflight.json"));
        if (!ok) {
            System.exit(1);
        }
    }

    private static String quoteList(List<String> l) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) {
            sb.append(i == 0 ? "" : ", ").append('"').append(l.get(i)).append('"');
        }
        return sb.append(']').toString();
    }
}
