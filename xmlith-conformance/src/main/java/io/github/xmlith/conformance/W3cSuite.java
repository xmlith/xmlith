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
package io.github.xmlith.conformance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Loads the W3C XML Conformance Test Suite 20130923 test catalogue and classifies every case
 * against the declared SECURE_XML10 profile <b>before</b> any case is executed
 * (docs/reference/feature-matrix.md). The catalogue files are trusted local test metadata read with
 * the JDK DOM parser (external DTD loading disabled); test documents themselves are only read
 * as bytes and parsed by the engine under test.
 */
public final class W3cSuite {

    /** Sub-catalogues of xmlconf.xml (entity file, xml:base), in catalogue order. */
    static final String[][] CATALOGUES = {
        {"xmltest/xmltest.xml", "xmltest/"},
        {"japanese/japanese.xml", "japanese/"},
        {"sun/sun-valid.xml", "sun/"},
        {"sun/sun-invalid.xml", "sun/"},
        {"sun/sun-not-wf.xml", "sun/"},
        {"sun/sun-error.xml", "sun/"},
        {"oasis/oasis.xml", "oasis/"},
        {"ibm/ibm_oasis_invalid.xml", "ibm/"},
        {"ibm/ibm_oasis_not-wf.xml", "ibm/"},
        {"ibm/ibm_oasis_valid.xml", "ibm/"},
        {"ibm/xml-1.1/ibm_invalid.xml", "ibm/xml-1.1/"},
        {"ibm/xml-1.1/ibm_not-wf.xml", "ibm/xml-1.1/"},
        {"ibm/xml-1.1/ibm_valid.xml", "ibm/xml-1.1/"},
        {"eduni/errata-2e/errata2e.xml", "eduni/errata-2e/"},
        {"eduni/xml-1.1/xml11.xml", "eduni/xml-1.1/"},
        {"eduni/namespaces/1.0/rmt-ns10.xml", "eduni/namespaces/1.0/"},
        {"eduni/namespaces/1.1/rmt-ns11.xml", "eduni/namespaces/1.1/"},
        {"eduni/errata-3e/errata3e.xml", "eduni/errata-3e/"},
        {"eduni/namespaces/errata-1e/errata1e.xml", "eduni/namespaces/errata-1e/"},
        {"eduni/errata-4e/errata4e.xml", "eduni/errata-4e/"},
        // xmlconf.xml declares xml:base="eduni/namespaces/misc/" for this catalogue, but the files are in eduni/misc/
        {"eduni/misc/ht-bh.xml", "eduni/misc/"},
    };

    public enum Category {
        /** In profile: valid/invalid must parse, not-wf must be rejected. */
        APPLICABLE,
        /** Contains a DOCTYPE: the secure profile must reject it (policy). */
        PROHIBITED_DOCTYPE,
        /** Declares or is encoded in a non-UTF-8 encoding: must be rejected as unsupported (Adds UTF-16). */
        OUT_OF_PROFILE_ENCODING,
        /** XML 1.1 / Namespaces 1.1 test: documents declaring version 1.1 must be rejected as unsupported. */
        OUT_OF_PROFILE_XML11,
        /** Applies only to editions 1-4 of XML 1.0; the profile implements the Fifth Edition. */
        OUT_OF_PROFILE_EDITION,
        /** Tests for processors that are not namespace-aware; the profile is always namespace-aware. */
        OUT_OF_PROFILE_NON_NAMESPACE,
        /** Optional "error" tests: processors may or may not report them. */
        NOT_APPLICABLE_OPTIONAL_ERROR
    }

    public record Case(String id, String type, String entities, String uri, String sections, String recommendation,
                       String version, String namespace, String edition, String output, Path file, Path outputFile,
                       Category category, String reason) {
    }

    private W3cSuite() {
    }

    public static Path root(Path repo) {
        return repo.resolve("testdata/external/xmlconf");
    }

    public static List<Case> load(Path root) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(false);
        f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        f.setExpandEntityReferences(false);
        DocumentBuilder db = f.newDocumentBuilder();
        db.setEntityResolver((p, s) -> {
            throw new IOException("external entity resolution denied in catalogue loader: " + s);
        });
        List<Case> out = new ArrayList<>();
        for (String[] cat : CATALOGUES) {
            Path file = root.resolve(cat[0]);
            // sub-catalogues are external parsed entities (text declaration + several elements): wrap them
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text.startsWith("<?xml")) {
                text = text.substring(text.indexOf("?>") + 2);
            }
            Document d = db.parse(new org.xml.sax.InputSource(new java.io.StringReader("<CATALOGUE>" + text + "</CATALOGUE>")));
            NodeList tests = d.getElementsByTagName("TEST");
            Path base = root.resolve(cat[1]);
            for (int i = 0; i < tests.getLength(); i++) {
                Element t = (Element) tests.item(i);
                String uri = t.getAttribute("URI");
                String output = t.getAttribute("OUTPUT");
                Path doc = base.resolve(uri).normalize();
                Path outFile = output.isEmpty() ? null : base.resolve(output).normalize();
                String type = t.getAttribute("TYPE");
                String rec = t.getAttribute("RECOMMENDATION");
                String version = t.getAttribute("VERSION");
                String ns = t.getAttribute("NAMESPACE");
                String edition = t.getAttribute("EDITION");
                String[] cls = classify(doc, type, rec, version, ns, edition);
                out.add(new Case(t.getAttribute("ID"), type, t.getAttribute("ENTITIES"), uri, t.getAttribute("SECTIONS"), rec,
                        version, ns, edition, output, doc, outFile, Category.valueOf(cls[0]), cls[1]));
            }
        }
        return out;
    }

    /** Classification rules (frozen before execution; docs/reference/feature-matrix.md). */
    static String[] classify(Path doc, String type, String rec, String version, String ns, String edition) throws IOException {
        if (type.equals("error")) {
            return new String[]{"NOT_APPLICABLE_OPTIONAL_ERROR", "optional error test"};
        }
        if (rec.equals("XML1.1") || rec.equals("NS1.1") || version.equals("1.1")) {
            return new String[]{"OUT_OF_PROFILE_XML11", "XML 1.1 / Namespaces 1.1 test"};
        }
        if (!edition.isEmpty() && !edition.contains("5")) {
            return new String[]{"OUT_OF_PROFILE_EDITION", "applies to XML 1.0 editions " + edition};
        }
        if (ns.equals("no")) {
            return new String[]{"OUT_OF_PROFILE_NON_NAMESPACE", "requires a non-namespace-aware processor"};
        }
        byte[] b = Files.readAllBytes(doc);
        String enc = RULES_VERSION == 1 ? encodingProblem(b) : encodingProblemV2(b);
        if (enc != null) {
            return new String[]{"OUT_OF_PROFILE_ENCODING", enc};
        }
        if (hasDoctype(RULES_VERSION == 1 ? b : asciiView(b))) {
            return new String[]{"PROHIBITED_DOCTYPE", "document type declaration"};
        }
        return new String[]{"APPLICABLE", "in profile"};
    }

    /**
     * Classification rules version: 1 = (UTF-8 only, frozen 2026-11-27, results),
     * 2 = encodings (frozen before execution, 2026-11-28; docs/reference/feature-matrix.md "Rules v2").
     */
    public static final int RULES_VERSION = Integer.getInteger("xmlith.w3cRules", 2);

    /** v2: UTF-16 documents are decoded before the (byte-oriented) DOCTYPE scan; other inputs are scanned as is. */
    static byte[] asciiView(byte[] b) {
        int n = b.length;
        int b0 = n > 0 ? b[0] & 0xFF : -1;
        int b1 = n > 1 ? b[1] & 0xFF : -1;
        java.nio.charset.Charset cs = null;
        if ((b0 == 0xFE && b1 == 0xFF) || (b0 == 0 && b1 == 0x3C)) {
            cs = StandardCharsets.UTF_16BE;
        } else if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0x3C && b1 == 0)) {
            cs = StandardCharsets.UTF_16LE;
        }
        return cs == null ? b : new String(b, cs).getBytes(StandardCharsets.UTF_8);
    }

    /** v2: out of profile only when the encoding (signature or a syntactically valid declared name) is unsupported. */
    static String encodingProblemV2(byte[] b) {
        int n = b.length;
        int b0 = n > 0 ? b[0] & 0xFF : -1;
        int b1 = n > 1 ? b[1] & 0xFF : -1;
        int b2 = n > 2 ? b[2] & 0xFF : -1;
        int b3 = n > 3 ? b[3] & 0xFF : -1;
        if ((b0 == 0 && b1 == 0 && b2 == 0xFE && b3 == 0xFF) || (b0 == 0xFF && b1 == 0xFE && b2 == 0 && b3 == 0)
                || (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0x3C) || (b0 == 0x3C && b1 == 0 && b2 == 0 && b3 == 0)) {
            return "UTF-32 (unsupported)";
        }
        if (b0 == 0x4C && b1 == 0x6F && b2 == 0xA7 && b3 == 0x94) {
            return "EBCDIC (unsupported)";
        }
        if ((b0 == 0xFE && b1 == 0xFF) || (b0 == 0xFF && b1 == 0xFE) || (b0 == 0 && b1 == 0x3C) || (b0 == 0x3C && b1 == 0)) {
            return null; // UTF-16: supported
        }
        String v1 = encodingProblem(b);
        if (v1 == null || !v1.startsWith("declared encoding ")) {
            return v1;
        }
        String name = v1.substring("declared encoding ".length());
        if (!name.matches("[A-Za-z][A-Za-z0-9._-]*")) {
            return null; // not an encoding name: a malformed declaration, judged by the parser (not-wf cases)
        }
        String up = name.toUpperCase(java.util.Locale.ROOT);
        java.util.Set<String> supported = java.util.Set.of("UTF-8", "UTF-16", "UTF-16LE", "UTF-16BE", "US-ASCII", "ASCII",
                "ISO-8859-1", "LATIN1", "ISO8859-1", "ISO_8859-1", "ISO-8859-2", "ISO-8859-3", "ISO-8859-4", "ISO-8859-5",
                "ISO-8859-6", "ISO-8859-7", "ISO-8859-8", "ISO-8859-9", "ISO-8859-13", "ISO-8859-15", "ISO-8859-16", "CP1252",
                "WINDOWS-1250", "WINDOWS-1251", "WINDOWS-1252", "WINDOWS-1253", "WINDOWS-1254", "WINDOWS-1255", "WINDOWS-1256",
                "WINDOWS-1257", "WINDOWS-1258");
        return supported.contains(up) ? null : "declared encoding " + name + " (unsupported)";
    }

    /** Non-null description when the document is not UTF-8 per BOM, signature or declaration (rules v1). */
    static String encodingProblem(byte[] b) {
        int n = b.length;
        int b0 = n > 0 ? b[0] & 0xFF : -1;
        int b1 = n > 1 ? b[1] & 0xFF : -1;
        int b2 = n > 2 ? b[2] & 0xFF : -1;
        if ((b0 == 0xFE && b1 == 0xFF) || (b0 == 0xFF && b1 == 0xFE)) {
            return "UTF-16 byte order mark";
        }
        if ((b0 == 0 && b1 == 0x3C) || (b0 == 0x3C && b1 == 0 && b2 == 0x3F)) {
            return "UTF-16 signature";
        }
        int s = (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) ? 3 : 0;
        String head = new String(b, s, Math.min(n - s, 200), StandardCharsets.ISO_8859_1);
        if (head.startsWith("<?xml") && head.length() > 5 && isSpace(head.charAt(5))) {
            int end = head.indexOf("?>");
            String decl = end > 0 ? head.substring(0, end) : head;
            int k = decl.indexOf("encoding");
            if (k > 0) {
                int q = k + 8;
                while (q < decl.length() && (isSpace(decl.charAt(q)) || decl.charAt(q) == '=')) {
                    q++;
                }
                if (q < decl.length() && (decl.charAt(q) == '"' || decl.charAt(q) == '\'')) {
                    int e = decl.indexOf(decl.charAt(q), q + 1);
                    if (e > q) {
                        String name = decl.substring(q + 1, e);
                        if (!name.equalsIgnoreCase("UTF-8")) {
                            return "declared encoding " + name;
                        }
                    }
                }
            }
        }
        return null;
    }

    /** True if the prolog (after BOM, XML declaration, comments, PIs, whitespace) starts a DOCTYPE. */
    static boolean hasDoctype(byte[] b) {
        String s = new String(b, StandardCharsets.ISO_8859_1);
        int i = s.startsWith("ï»¿") ? 3 : 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (isSpace(c)) {
                i++;
            } else if (s.startsWith("<?", i)) {
                int e = s.indexOf("?>", i + 2);
                if (e < 0) {
                    return false;
                }
                i = e + 2;
            } else if (s.startsWith("<!--", i)) {
                int e = s.indexOf("-->", i + 4);
                if (e < 0) {
                    return false;
                }
                i = e + 3;
            } else {
                return s.startsWith("<!DOCTYPE", i);
            }
        }
        return false;
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }
}
