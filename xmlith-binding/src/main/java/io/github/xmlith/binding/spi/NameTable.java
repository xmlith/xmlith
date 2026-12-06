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
package io.github.xmlith.binding.spi;

import java.util.Objects;
import io.github.xmlith.core.internal.Utf8;
import io.github.xmlith.core.internal.XmlChars;

/**
 * Immutable table of expanded names (namespace URI, local name) used by generated codecs for symbol-id dispatch.
 * Created once per codec class as a static constant; resolved per document by {@link BindingReader}.
 * Names are validated at creation (NCName, well-formed Unicode), so a table can never match a malformed name.
 */
public final class NameTable {
    final String[] uri;
    final String[] local;
    final byte[][] uriUtf8;
    final byte[][] localUtf8;

    private NameTable(String[] uri, String[] local) {
        this.uri = uri;
        this.local = local;
        this.uriUtf8 = new byte[uri.length][];
        this.localUtf8 = new byte[uri.length][];
        for (int i = 0; i < uri.length; i++) {
            if (!XmlChars.isNCName(local[i])) {
                throw new IllegalArgumentException("not an NCName: '" + local[i] + "'");
            }
            uriUtf8[i] = Utf8.encodeStrict(uri[i], "namespace URI");
            localUtf8[i] = Utf8.encodeStrict(local[i], "local name");
        }
    }

    /** Pairs: uri0, local0, uri1, local1, ... ({@code ""} = no namespace). */
    public static NameTable of(String... uriLocalPairs) {
        if (uriLocalPairs.length % 2 != 0) {
            throw new IllegalArgumentException("uri/local pairs expected");
        }
        int n = uriLocalPairs.length / 2;
        String[] u = new String[n];
        String[] l = new String[n];
        for (int i = 0; i < n; i++) {
            u[i] = Objects.requireNonNull(uriLocalPairs[2 * i]);
            l[i] = Objects.requireNonNull(uriLocalPairs[2 * i + 1]);
        }
        return new NameTable(u, l);
    }

    public int size() {
        return uri.length;
    }

    public String uri(int i) {
        return uri[i];
    }

    public String local(int i) {
        return local[i];
    }
}
