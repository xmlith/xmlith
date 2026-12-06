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
package io.github.xmlith.jaxp.spi;

import io.github.xmlith.jaxp.ProviderErrorCode;

/**
 * Per-operation record of denied provider requests (resource resolution, extension calls, secondary output). Deny
 * resolvers record here and then throw; the bridge classifies a failure by what was recorded instead of by provider
 * message text, and fails an operation that recorded a denial even when the provider swallowed it (for example
 * {@code doc-available()} returning false).
 */
public final class Denials {
    private ProviderErrorCode first;
    private String what;
    private int count;

    public synchronized void record(ProviderErrorCode code, String what) {
        if (first == null) {
            first = code;
            this.what = what;
        }
        count++;
    }

    public synchronized boolean any() {
        return first != null;
    }

    public synchronized ProviderErrorCode first() {
        return first;
    }

    /** Redaction-safe description of the first denial (kind of request, never the URI). */
    public synchronized String firstWhat() {
        return what;
    }

    public synchronized int count() {
        return count;
    }
}
