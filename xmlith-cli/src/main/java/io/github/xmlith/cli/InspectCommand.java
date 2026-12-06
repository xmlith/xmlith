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

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.xmlith.GzipStats;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.internal.CursorImpl;

/**
 * {@code xmlith inspect}: document facts from one pass of the native cursor (well-formedness, encoding, XML
 * declaration, root, depth, counts, namespaces, size, gzip). Facts go to standard output (text or JSON); for a
 * malformed document the facts gathered up to the error are printed and the exit code is 1.
 */
final class InspectCommand implements Command {
    /** Distinct namespace declarations listed at most (the count is always complete). */
    static final int MAX_LISTED_NAMESPACES = 256;

    @Override
    public String name() {
        return "inspect";
    }

    @Override
    public String summary() {
        return "print document facts (well-formedness, encoding, root, depth, counts, namespaces, size, gzip)";
    }

    @Override
    public String help() {
        return """
                Usage: xmlith inspect --input FILE|- [--to text|json] [options]

                Reads the whole document once with the native cursor and prints its facts to standard output:
                well-formedness (with the first error's location), detected and declared encoding, XML version and
                standalone, root element, maximum depth, element/attribute/text/comment/PI counts, namespace
                declarations (distinct prefix=URI pairs, first %d listed), input size and gzip statistics.

                Options:
                  --to text|json             output format (default text)
                %s%s
                Exit codes: 0 well-formed, 1 not well-formed or rejected (facts up to the error are printed),
                3 I/O, 4 limit exceeded, 130 cancelled.

                Example:
                  xmlith inspect -i orders.xml.gz --to json
                """.formatted(MAX_LISTED_NAMESPACES, HelpText.INPUT, HelpText.LIMITS);
    }

    @Override
    public void options(Args.Spec s) {
        Io.inputOptions(s);
        Io.limitOptions(s);
        s.value("--to");
    }

    /** Facts gathered by one cursor pass. */
    static final class Facts {
        String source;
        long fileBytes = -1;
        boolean gzip;
        GzipStats gzipStats;
        String inputEncoding;
        String declaredEncoding;
        String version;
        Boolean standalone;
        String rootName;
        String rootNamespace;
        int maxDepth;
        long elements;
        long attributes;
        long texts;
        long cdata;
        long comments;
        long pis;
        long namespaceDeclarations;
        final Set<String> namespaces = new LinkedHashSet<>();
        boolean namespacesTruncated;
        XmlException error;
    }

    @Override
    public int run(Args.Parsed p, Context ctx) throws CliException {
        String to = Args.choice("--to", p.get("--to", "text"), "text", "json");
        XmlLimits limits = Io.limits(p);
        Io.Input in = Io.input(p, ctx.stdin);
        ctx.source = in.name;
        Facts f = new Facts();
        f.source = in.name;
        f.gzip = in.gzip;
        if (in.path != null) {
            try {
                f.fileBytes = Files.size(in.path);
            } catch (IOException e) {
                throw CliException.of(Io.readError(in.name, e));
            }
        }
        XmlEngine engine = XmlEngine.builder().limits(limits).build();
        try (XmlCursor c = engine.open(in.streamingSource(ctx.cancel))) {
            try {
                scan(c, f, ctx.cancel);
            } finally {
                encoding(c, f);
            }
        } catch (XmlException e) {
            f.error = e;
        }
        f.gzipStats = in.gzipStats();
        if (f.error != null && (ctx.cancel.cancelled() || ExitCodes.of(f.error.code()) != ExitCodes.INVALID)) {
            // not a property of the document (I/O, limit, cancellation): no facts, just the failure
            throw CliException.of(f.error);
        }
        ctx.print(to.equals("json") ? json(f) : text(f));
        if (f.error != null) {
            throw CliException.of(f.error);
        }
        ctx.diag.result("WELL_FORMED", ExitCodes.OK, new Json().put("source", in.name), in.name + ": well-formed", false);
        return ExitCodes.OK;
    }

    private static void scan(XmlCursor c, Facts f, Cancellation cancel) {
        XmlEvent e;
        while ((e = c.next()) != XmlEvent.END_DOCUMENT) {
            switch (e) {
                case START_ELEMENT -> {
                    f.elements++;
                    if (f.rootName == null) {
                        f.rootName = c.name().qualifiedName();
                        f.rootNamespace = c.namespaceUri();
                    }
                    f.maxDepth = Math.max(f.maxDepth, c.depth());
                    f.attributes += c.attributeCount();
                    int nd = c.namespaceDeclarationCount();
                    f.namespaceDeclarations += nd;
                    for (int i = 0; i < nd; i++) {
                        String pfx = c.namespaceDeclarationPrefix(i);
                        String pair = (pfx == null || pfx.isEmpty() ? "" : pfx) + "=" + c.namespaceDeclarationUri(i);
                        if (f.namespaces.size() < MAX_LISTED_NAMESPACES) {
                            f.namespaces.add(pair);
                        } else if (!f.namespaces.contains(pair)) {
                            f.namespacesTruncated = true;
                        }
                    }
                    if ((f.elements & 1023) == 0) {
                        cancel.check();
                    }
                }
                case TEXT -> f.texts++;
                case CDATA -> f.cdata++;
                case COMMENT -> f.comments++;
                case PROCESSING_INSTRUCTION -> f.pis++;
                default -> {
                }
            }
        }
    }

    /** Encoding facts: the public cursor has no accessor; read them like xmlith-stax does (reported library request). */
    private static void encoding(XmlCursor c, Facts f) {
        if (c instanceof CursorImpl ci) {
            f.inputEncoding = ci.parser().inputEncoding();
            f.declaredEncoding = ci.parser().declaredEncoding();
            f.version = ci.parser().declaredVersion();
            f.standalone = ci.parser().declaredStandalone();
        }
    }

    private static String text(Facts f) {
        StringBuilder b = new StringBuilder();
        line(b, "source", f.source);
        line(b, "well-formed", f.error == null ? "yes" : "no");
        if (f.error != null) {
            line(b, "error", f.error.code() + " at line " + f.error.location().line() + ", column " + f.error.location().column()
                    + " (offset " + f.error.location().byteOffset() + "): " + Diagnostics.redact(Diagnostics.rawMessage(f.error)));
        }
        line(b, "encoding", f.inputEncoding == null ? "unknown" : f.inputEncoding);
        line(b, "declared-encoding", f.declaredEncoding == null ? "(none)" : f.declaredEncoding);
        line(b, "xml-version", f.version == null ? "(no declaration)" : f.version);
        line(b, "standalone", f.standalone == null ? "(not declared)" : f.standalone.toString());
        line(b, "root", f.rootName == null ? "(none)" : f.rootName + (f.rootNamespace == null || f.rootNamespace.isEmpty() ? ""
                : " {" + f.rootNamespace + "}"));
        line(b, "max-depth", Integer.toString(f.maxDepth));
        line(b, "elements", Long.toString(f.elements));
        line(b, "attributes", Long.toString(f.attributes));
        line(b, "text-nodes", Long.toString(f.texts));
        line(b, "cdata-sections", Long.toString(f.cdata));
        line(b, "comments", Long.toString(f.comments));
        line(b, "processing-instructions", Long.toString(f.pis));
        line(b, "namespace-declarations", Long.toString(f.namespaceDeclarations));
        for (String ns : f.namespaces) {
            line(b, "namespace", ns.startsWith("=") ? "(default)" + ns : ns);
        }
        if (f.namespacesTruncated) {
            line(b, "namespace", "... (more than " + MAX_LISTED_NAMESPACES + " distinct; list truncated)");
        }
        line(b, "size-bytes", f.fileBytes >= 0 ? Long.toString(f.fileBytes) : "unknown (standard input)");
        line(b, "gzip", f.gzip ? "yes" : "no");
        if (f.gzip && f.gzipStats != null) {
            line(b, "gzip-compressed-bytes", Long.toString(f.gzipStats.compressedBytes()));
            line(b, "gzip-decompressed-bytes", Long.toString(f.gzipStats.decompressedBytes()));
            line(b, "gzip-members", Integer.toString(f.gzipStats.members()));
        }
        return b.toString();
    }

    private static void line(StringBuilder b, String k, String v) {
        b.append(k).append(": ").append(v).append('\n');
    }

    private static String json(Facts f) {
        Json j = new Json().put("source", f.source).put("wellFormed", f.error == null);
        if (f.error != null) {
            Json e = new Json().put("code", f.error.code().name()).put("category", f.error.category().name())
                    .put("message", Diagnostics.redact(Diagnostics.rawMessage(f.error))).put("line", f.error.location().line())
                    .put("column", f.error.location().column()).put("offset", f.error.location().byteOffset());
            j.raw("error", e.toString());
        }
        j.put("encoding", f.inputEncoding).put("declaredEncoding", f.declaredEncoding).put("xmlVersion", f.version);
        j.raw("standalone", f.standalone == null ? "null" : f.standalone.toString());
        j.put("root", f.rootName).put("rootNamespace", f.rootNamespace).put("maxDepth", f.maxDepth).put("elements", f.elements)
                .put("attributes", f.attributes).put("textNodes", f.texts).put("cdataSections", f.cdata).put("comments", f.comments)
                .put("processingInstructions", f.pis).put("namespaceDeclarations", f.namespaceDeclarations);
        List<String> ns = new ArrayList<>();
        for (String pair : f.namespaces) {
            int eq = pair.indexOf('=');
            ns.add(new Json().put("prefix", pair.substring(0, eq)).put("uri", pair.substring(eq + 1)).toString());
        }
        j.raw("namespaces", Json.array(ns)).put("namespacesTruncated", f.namespacesTruncated);
        j.raw("sizeBytes", f.fileBytes >= 0 ? Long.toString(f.fileBytes) : "null").put("gzip", f.gzip);
        if (f.gzip && f.gzipStats != null) {
            j.raw("gzipStats", new Json().put("compressedBytes", f.gzipStats.compressedBytes())
                    .put("decompressedBytes", f.gzipStats.decompressedBytes()).put("members", f.gzipStats.members()).toString());
        }
        return j + "\n";
    }
}
