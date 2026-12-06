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
package io.github.xmlith.core.internal;

import java.util.Arrays;

/**
 * In-scope prefix bindings with O(1) lookup: {@code uriOf[prefixSymbol]} holds the current
 * URI ID (or -1 when unbound); declarations push (prefix, previous URI) onto an undo log that
 * is unwound when the declaring element ends. The default namespace is the binding of the
 * empty-string symbol; URI ID 0 means "no namespace".
 */
public final class NamespaceScopes {
    public static final int UNBOUND = -1;

    private final MemoryBudget budget;
    private int[] uriOf = new int[32];
    private int[] undoPrefix = new int[16];
    private int[] undoUri = new int[16];
    private int undoTop;
    private long reserved;

    public NamespaceScopes(MemoryBudget budget) {
        this.budget = budget;
        long initial = MemoryBudget.bytesOf(32, 4) + 2 * MemoryBudget.bytesOf(16, 4);
        if (!budget.tryReserve(initial)) {
            throw new MemoryBudget.Exhausted();
        }
        reserved = initial;
        Arrays.fill(uriOf, UNBOUND);
        uriOf[SymbolTable.EMPTY] = UriTable.NONE;
        uriOf[SymbolTable.XML] = UriTable.XML_NS;
    }

    public int uri(int prefixSym) {
        return prefixSym < uriOf.length ? uriOf[prefixSym] : UNBOUND;
    }

    public int mark() {
        return undoTop;
    }

    /** Changes whenever a binding is added or unwound (record context caching). */
    private long epoch;

    public long epoch() {
        return epoch;
    }

    /**
     * Fills the prefix symbols and URI ids currently in scope that were declared by the document (the default namespace
     * included when it is bound to a non-empty name); returns their count. Each prefix appears once.
     */
    public int inScope(int[] prefixes, int[] uriIds) {
        int n = 0;
        outer:
        for (int i = undoTop - 1; i >= 0; i--) {
            int ps = undoPrefix[i];
            for (int k = 0; k < n; k++) {
                if (prefixes[k] == ps) {
                    continue outer;
                }
            }
            int u = uriOf[ps];
            if (u == UNBOUND || ps == SymbolTable.EMPTY && u == UriTable.NONE) {
                if (ps == SymbolTable.EMPTY && u == UriTable.NONE) {
                    prefixes[n] = ps; // an undeclared default namespace (xmlns='') is context too
                    uriIds[n++] = u;
                }
                continue;
            }
            prefixes[n] = ps;
            uriIds[n++] = u;
        }
        return n;
    }

    public int declarations() {
        return undoTop;
    }

    /** Binds; returns false if the memory budget is exhausted (bindings unchanged). */
    public boolean bind(int prefixSym, int uriId) {
        if (prefixSym >= uriOf.length) {
            int old = uriOf.length;
            int cap = MemoryBudget.nextCapacity(old, prefixSym + 1L, 32);
            if (cap < 0) {
                return false;
            }
            long ob = MemoryBudget.bytesOf(old, 4);
            long nb = MemoryBudget.bytesOf(cap, 4);
            if (!budget.grow(ob, nb, () -> {
                uriOf = Arrays.copyOf(uriOf, cap);
                Arrays.fill(uriOf, old, cap, UNBOUND);
            })) {
                return false;
            }
            reserved += nb - ob;
        }
        if (undoTop == undoPrefix.length) {
            int cap = MemoryBudget.nextCapacity(undoTop, undoTop + 1L, 16);
            if (cap < 0) {
                return false;
            }
            long ob = 2 * MemoryBudget.bytesOf(undoTop, 4);
            long nb = 2 * MemoryBudget.bytesOf(cap, 4);
            if (!budget.grow(ob, nb, () -> {
                undoPrefix = Arrays.copyOf(undoPrefix, cap);
                undoUri = Arrays.copyOf(undoUri, cap);
            })) {
                return false;
            }
            reserved += nb - ob;
        }
        undoPrefix[undoTop] = prefixSym;
        undoUri[undoTop] = uriOf[prefixSym];
        undoTop++;
        uriOf[prefixSym] = uriId;
        epoch++;
        return true;
    }

    public long retainedBytes() {
        return uriOf.length == 0 ? 0
                : MemoryBudget.bytesOf(uriOf.length, 4) + MemoryBudget.bytesOf(undoPrefix.length, 4)
                        + MemoryBudget.bytesOf(undoUri.length, 4);
    }

    /** Restores bindings to the state at {@code mark}. */
    public void unwind(int mark) {
        if (undoTop > mark) {
            epoch++;
        }
        while (undoTop > mark) {
            undoTop--;
            uriOf[undoPrefix[undoTop]] = undoUri[undoTop];
        }
    }

    /** Ends a session lease: releases the reservation, keeps capacity (see {@link #reset()}). */
    public void clearForReuse() {
        budget.release(reserved);
        reserved = 0;
        undoTop = 0;
    }

    /** Starts a new document after {@link #clearForReuse()}: only predefined bindings, capacity bounded and re-reserved. */
    public void reset() {
        if (uriOf.length > 1024 || undoPrefix.length > 1024) {
            uriOf = new int[32];
            undoPrefix = new int[16];
            undoUri = new int[16];
        }
        long r = retainedBytes();
        if (!budget.tryReserve(r)) {
            throw new MemoryBudget.Exhausted();
        }
        reserved = r;
        Arrays.fill(uriOf, UNBOUND);
        uriOf[SymbolTable.EMPTY] = UriTable.NONE;
        uriOf[SymbolTable.XML] = UriTable.XML_NS;
        undoTop = 0;
    }

    /** Releases the reservation and drops the arrays. Idempotent. */
    public void release() {
        budget.release(reserved);
        reserved = 0;
        uriOf = undoPrefix = undoUri = new int[0];
        undoTop = 0;
    }
}
