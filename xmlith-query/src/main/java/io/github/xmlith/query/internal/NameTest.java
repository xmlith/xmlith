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
package io.github.xmlith.query.internal;

/**
 * An element or attribute name test with an expanded name: {@code uri == null} matches any namespace (only for
 * {@code *}); {@code local == null} matches any local name ({@code *} or {@code p:*}). "" is no namespace.
 */
public final class NameTest {
    public final String uri;
    public final String local;

    public NameTest(String uri, String local) {
        this.uri = uri;
        this.local = local;
    }

    public boolean any() {
        return uri == null && local == null;
    }

    public boolean matches(String u, String l) {
        return (uri == null || uri.equals(u)) && (local == null || local.equals(l));
    }

    /** Canonical form: {@code *}, {@code {uri}*}, {@code {uri}local}, {@code local}. */
    @Override
    public String toString() {
        if (uri == null) {
            return "*";
        }
        String u = uri.isEmpty() ? "" : "{" + uri + "}";
        return u + (local == null ? "*" : local);
    }
}
