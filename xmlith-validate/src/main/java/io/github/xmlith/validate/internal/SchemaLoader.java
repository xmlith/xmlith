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
package io.github.xmlith.validate.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.w3c.dom.ls.LSInput;
import org.w3c.dom.ls.LSResourceResolver;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.SchemaDiagnostic;
import io.github.xmlith.validate.SchemaException;
import io.github.xmlith.validate.SchemaLimits;
import io.github.xmlith.validate.SchemaResolver;
import io.github.xmlith.validate.SchemaSource;

/**
 * One compilation's resolution session: bounded reading, secure-parser check, approved-root confinement,
 * cycle detection, document/byte/depth limits. Single-threaded; discarded after compilation.
 */
public final class SchemaLoader {
    /** A loaded schema document. {@code real} is null for byte sources. */
    public record Doc(String systemId, byte[] bytes, Path real, int depth, Doc parent) {
        boolean onChain(Path p) {
            for (Doc d = this; d != null; d = d.parent) {
                if (p.equals(d.real)) {
                    return true;
                }
            }
            return false;
        }
    }

    public static final String SCHEME = "schema:/";

    private final SchemaResolver resolver;
    private final SchemaLimits limits;
    private final XmlEngine engine;
    private final Map<Path, Doc> byPath = new HashMap<>();
    private final Map<String, Doc> bySystemId = new HashMap<>();
    private final List<Doc> docs = new ArrayList<>();
    private long totalBytes;

    public SchemaLoader(SchemaResolver resolver, SchemaLimits limits) {
        this.resolver = resolver;
        this.limits = limits;
        this.engine = XmlEngine.builder().limits(XmlLimits.builder().maxInputBytes(limits.maxDocumentBytes()).build()).build();
    }

    public List<Doc> documents() {
        return List.copyOf(docs);
    }

    public Doc bySystemId(String id) {
        return bySystemId.get(id);
    }

    public SchemaLimits limits() {
        return limits;
    }

    public Doc loadMain(SchemaSource s) {
        if (s instanceof SchemaSource.Bytes b) {
            return register(new Doc(SCHEME + "main/" + safe(b.name()), check(b.data(), "main"), null, 0, null));
        }
        Path p = ((SchemaSource.PathSource) s).path();
        Path real;
        try {
            real = p.toRealPath();
        } catch (IOException e) {
            throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, "main", "main schema cannot be opened", -1);
        }
        if (!Files.isRegularFile(real)) {
            throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, "main", "main schema is not a regular file", -1);
        }
        int root = resolver.rootIndexOf(real);
        String id = root >= 0 ? idFor(root, real) : SCHEME + "main/" + safe(s.name());
        return register(new Doc(id, check(read(real, "main"), "main"), real, 0, null));
    }

    /**
     * Resolves a reference from {@code from}. {@code kind} is include/import/redefine; {@code namespace} is the import
     * namespace or null; {@code location} the literal schemaLocation or null.
     */
    public Doc resolve(Doc from, String kind, String namespace, String location) {
        String what = kind + (location != null ? " '" + location + "'" : " namespace '" + namespace + "'");
        if (resolver.isDenyAll()) {
            throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, from.systemId(), what + ": resolution denied (deny-all policy)", -1);
        }
        Path target = null;
        if (location != null) {
            target = resolver.locationCatalog().get(location);
        }
        if (target == null && namespace != null) {
            target = resolver.namespaceCatalog().get(namespace);
        }
        if (target == null && location != null) {
            target = local(from, location, what);
        }
        if (target == null) {
            throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, from.systemId(), what + ": not in the offline catalog", -1);
        }
        Path real;
        try {
            real = target.toRealPath();
        } catch (IOException e) {
            throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, from.systemId(), what + ": not found under an approved root", -1);
        }
        int root = resolver.rootIndexOf(real);
        if (root < 0 || !Files.isRegularFile(real)) {
            throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, from.systemId(), what + ": outside the approved roots", -1);
        }
        if (from.onChain(real)) {
            if (!resolver.allowCycles()) {
                throw fail(XmlErrorCode.SCHEMA_RESOLUTION_CYCLE, from.systemId(), what + ": include/import cycle", -1);
            }
            return byPath.get(real);
        }
        Doc known = byPath.get(real);
        if (known != null) {
            return known;
        }
        int depth = from.depth() + 1;
        if (depth > limits.maxResolutionDepth()) {
            throw fail(XmlErrorCode.SCHEMA_LIMIT, from.systemId(), what + ": resolution depth exceeds " + limits.maxResolutionDepth(),
                    limits.maxResolutionDepth());
        }
        return register(new Doc(idFor(root, real), check(read(real, from.systemId()), idFor(root, real)), real, depth, from));
    }

    private Path local(Doc from, String location, String what) {
        URI u;
        try {
            u = new URI(location);
        } catch (URISyntaxException e) {
            throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, from.systemId(), what + ": invalid location", -1);
        }
        String scheme = u.getScheme();
        if (scheme == null) {
            if (u.getRawAuthority() != null || u.getPath() == null || u.getPath().isEmpty() || from.real() == null) {
                return null;
            }
            Path base = from.real().getParent();
            return base == null ? null : base.resolve(u.getPath()).normalize();
        }
        if (scheme.equals("file") && u.getRawAuthority() == null) {
            return Path.of(u).normalize();
        }
        if (scheme.equals("schema") && location.startsWith(SCHEME)) {
            String rest = location.substring(SCHEME.length());
            int slash = rest.indexOf('/');
            if (slash > 0) {
                try {
                    int idx = Integer.parseInt(rest.substring(0, slash));
                    if (idx >= 0 && idx < resolver.approvedRoots().size()) {
                        return resolver.approvedRoots().get(idx).resolve(new URI(null, null, rest.substring(slash + 1), null).getPath()).normalize();
                    }
                } catch (NumberFormatException | URISyntaxException e) {
                    return null;
                }
            }
            return null;
        }
        throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, from.systemId(), what + ": scheme '" + scheme + "' is never resolved (offline only)", -1);
    }

    private String idFor(int root, Path real) {
        Path rel = resolver.approvedRoots().get(root).relativize(real);
        StringBuilder b = new StringBuilder(SCHEME).append(root);
        for (Path part : rel) {
            b.append('/').append(part);
        }
        return b.toString();
    }

    private static String safe(String name) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < name.length() && b.length() < 64; i++) {
            char c = name.charAt(i);
            b.append(Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_' ? c : '_');
        }
        return b.length() == 0 ? "schema" : b.toString();
    }

    private Doc register(Doc d) {
        if (docs.size() >= limits.maxDocuments()) {
            throw fail(XmlErrorCode.SCHEMA_LIMIT, d.systemId(), "more than " + limits.maxDocuments() + " schema documents", limits.maxDocuments());
        }
        totalBytes += d.bytes().length;
        if (totalBytes > limits.maxTotalBytes()) {
            throw fail(XmlErrorCode.SCHEMA_LIMIT, d.systemId(), "schema documents exceed " + limits.maxTotalBytes() + " bytes in total",
                    limits.maxTotalBytes());
        }
        docs.add(d);
        bySystemId.put(d.systemId(), d);
        if (d.real() != null) {
            byPath.put(d.real(), d);
        }
        return d;
    }

    private byte[] read(Path real, String doc) {
        long max = limits.maxDocumentBytes();
        try (InputStream in = Files.newInputStream(real)) {
            byte[] b = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 16, max + 1));
            if (b.length > max) {
                throw fail(XmlErrorCode.SCHEMA_LIMIT, doc, "schema document exceeds " + max + " bytes", max);
            }
            return b;
        } catch (IOException e) {
            throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, doc, "schema document cannot be read", -1);
        }
    }

    /** Secure-parser check of a schema document (DOCTYPE prohibited, kernel limits); returns the bytes. */
    private byte[] check(byte[] b, String doc) {
        if (b.length > limits.maxDocumentBytes()) {
            throw fail(XmlErrorCode.SCHEMA_LIMIT, doc, "schema document exceeds " + limits.maxDocumentBytes() + " bytes", limits.maxDocumentBytes());
        }
        try (XmlCursor c = engine.open(XmlSource.bytes(b))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                // well-formedness only
            }
        } catch (XmlException x) {
            throw new SchemaException(List.of(new SchemaDiagnostic(x.code(), doc, x.location().line(), x.location().column(), "",
                    "schema document rejected by the secure parser: " + x.getMessage())), x.limit(), x);
        }
        return b;
    }

    public static SchemaException fail(XmlErrorCode code, String doc, String message, long limit) {
        return new SchemaException(List.of(new SchemaDiagnostic(code, doc, -1, -1, "", message)), limit, null);
    }

    /** Provider adapter: every request goes through {@link #resolve}; denial throws (never falls back to the provider). */
    public LSResourceResolver lsResolver() {
        return (type, namespaceURI, publicId, systemId, baseURI) -> {
            Doc from = baseURI == null ? null : bySystemId.get(baseURI);
            if (from == null) {
                throw fail(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, String.valueOf(baseURI), "reference from an unknown document", -1);
            }
            String ns = namespaceURI == null || namespaceURI.isEmpty() ? null : namespaceURI;
            Doc d = resolve(from, "reference", ns, systemId);
            return new Input(d.systemId(), d.bytes());
        };
    }

    /** Minimal {@link LSInput} over pre-checked bytes. */
    static final class Input implements LSInput {
        private final String systemId;
        private final byte[] bytes;

        Input(String systemId, byte[] bytes) {
            this.systemId = systemId;
            this.bytes = bytes;
        }

        @Override public java.io.Reader getCharacterStream() { return null; }
        @Override public void setCharacterStream(java.io.Reader r) { throw new UnsupportedOperationException(); }
        @Override public InputStream getByteStream() { return new ByteArrayInputStream(bytes); }
        @Override public void setByteStream(InputStream s) { throw new UnsupportedOperationException(); }
        @Override public String getStringData() { return null; }
        @Override public void setStringData(String s) { throw new UnsupportedOperationException(); }
        @Override public String getSystemId() { return systemId; }
        @Override public void setSystemId(String s) { throw new UnsupportedOperationException(); }
        @Override public String getPublicId() { return null; }
        @Override public void setPublicId(String s) { throw new UnsupportedOperationException(); }
        @Override public String getBaseURI() { return systemId; }
        @Override public void setBaseURI(String s) { throw new UnsupportedOperationException(); }
        @Override public String getEncoding() { return null; }
        @Override public void setEncoding(String s) { throw new UnsupportedOperationException(); }
        @Override public boolean getCertifiedText() { return false; }
        @Override public void setCertifiedText(boolean b) { throw new UnsupportedOperationException(); }
    }
}
