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
package io.github.xmlith.saxon.internal;

import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.spi.Denials;

/**
 * Attribution of denials recorded by configuration-level resolvers (shared by every run of one Processor) to the
 * operation running on the current thread. Saxon HE evaluates on the calling thread (multithreading is an EE feature
 * and is switched off), so a thread-confined scope is exact. Run-level resolvers record into the same scope.
 */
final class Scope implements AutoCloseable {
    private static final ThreadLocal<Denials> CURRENT = new ThreadLocal<>();

    private final Denials previous;
    final Denials denials = new Denials();

    private Scope() {
        previous = CURRENT.get();
        CURRENT.set(denials);
    }

    static Scope open() {
        return new Scope();
    }

    /** The current operation's denials, or a detached recorder outside an operation. */
    static Denials current() {
        Denials d = CURRENT.get();
        return d != null ? d : new Denials();
    }

    /** Records into the current operation's denials (if any; a denial outside an operation is still refused). */
    static void record(ProviderErrorCode code, String what) {
        Denials d = CURRENT.get();
        if (d != null) {
            d.record(code, what);
        }
    }

    @Override
    public void close() {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
