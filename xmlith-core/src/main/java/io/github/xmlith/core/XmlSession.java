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
package io.github.xmlith.core;

import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.internal.ByteInput;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Encodings;
import io.github.xmlith.core.internal.Parser;
import io.github.xmlith.core.internal.Sources;

/**
 * Explicit reusable parsing session. Opens documents one at a time with the same
 * semantics, limits and ownership rules as {@link XmlEngine#open}, reusing one bounded parser
 * workspace between documents instead of re-creating buffers and name tables.
 *
 * <p><b>Ownership:</b> single owner, not thread-safe. At most one cursor of a session is open at a
 * time; opening another while it is open is an {@link IllegalStateException}. Every document starts
 * from fully reset state (names, namespaces, quotas, counters, locations, caches); nothing of an
 * earlier document is observable. A workspace that saw an unexpected failure is discarded. Views of
 * an earlier cursor stay stale forever.
 *
 * <pre>{@code
 * try (XmlSession session = engine.newSession()) {
 *     for (byte[] message : messages) {
 *         try (XmlCursor c = session.open(XmlSource.bytes(message))) { ... }
 *     }
 * }
 * }</pre>
 */
public final class XmlSession implements AutoCloseable {
    private final XmlLimits limits;
    private Parser workspace;
    private CursorImpl active;
    private boolean closed;
    private long documents;
    private long workspacesCreated;

    XmlSession(XmlLimits limits) {
        this.limits = limits;
    }

    public XmlCursor open(XmlSource source) {
        Objects.requireNonNull(source, "source");
        if (closed) {
            throw XmlEngine.rejectOwned(source, new IllegalStateException("session closed"));
        }
        if (active != null && !active.isReleased()) {
            throw XmlEngine.rejectOwned(source,
                    new IllegalStateException("the session's previous cursor is still open; close it first"));
        }
        Parser p = workspace;
        workspace = null; // leased: returned by leaseEnded unless poisoned
        CursorImpl c;
        if (source instanceof XmlSource.Bytes b && !Encodings.detect(b.data(), b.offset(), Math.min(b.length(), Encodings.HEAD)).transcoded()) {
            c = new CursorImpl(inMemory(p, b.data(), b.offset(), b.length()), this::leaseEnded); // UTF-8 fast path
            documents++;
            active = c;
            return c;
        }
        Sources.Prepared prep = XmlEngine.prepare(source, limits);
        if (prep.in() == null) {
            c = new CursorImpl(inMemory(p, prep.data(), prep.off(), prep.len()), this::leaseEnded);
        } else {
            ByteInput in = prep.in();
            c = new CursorImpl(XmlEngine.initialize(in, () -> streaming(p, in, prep.enc())), this::leaseEnded);
        }
        documents++;
        active = c;
        return c;
    }

    private Parser inMemory(Parser p, byte[] data, int off, int len) {
        if (p != null) {
            try {
                p.reset(data, off, len);
                return p;
            } catch (XmlException | IllegalStateException e) {
                // retained state does not fit or is inconsistent: fall through to a fresh workspace
            }
        }
        workspacesCreated++;
        return new Parser(limits, data, off, len);
    }

    private Parser streaming(Parser p, ByteInput in, io.github.xmlith.core.internal.Encodings.Detected enc) {
        if (p != null) {
            try {
                p.reset(in, enc);
                return p;
            } catch (XmlException | IllegalStateException e) {
                // retained state does not fit or is inconsistent: fall through to a fresh workspace
            }
        }
        workspacesCreated++;
        return new Parser(limits, in, enc);
    }

    private void leaseEnded(Parser p, boolean poisoned) {
        try {
            p.endLease();
        } catch (RuntimeException e) {
            poisoned = true;
        }
        if (!poisoned && !closed) {
            workspace = p;
        }
    }

    /** Documents opened so far. */
    public long documents() {
        return documents;
    }

    /** Workspaces built so far (1 when every document reused the first; more after discards). */
    public long workspacesCreated() {
        return workspacesCreated;
    }

    /** Closes the open cursor (if any) and discards the workspace. Idempotent. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        workspace = null;
        if (active != null) {
            CursorImpl c = active;
            active = null;
            c.close();
        }
    }
}
