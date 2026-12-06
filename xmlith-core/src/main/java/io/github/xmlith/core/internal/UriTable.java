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

/** Interned namespace URIs. Fixed IDs: {@link #NONE} (""), {@link #XML_NS}, {@link #XMLNS_NS}. */
public final class UriTable extends InternTable {
    public static final int NONE = 0;
    public static final int XML_NS = 1;
    public static final int XMLNS_NS = 2;
    public static final String XML_NS_URI = "http://www.w3.org/XML/1998/namespace";
    public static final String XMLNS_NS_URI = "http://www.w3.org/2000/xmlns/";

    public UriTable(Quota quota, MemoryBudget budget) {
        super(quota, budget, 8, 256);
        predefine();
    }

    private static final byte[] NO_URI = new byte[0];
    private static final byte[] XML_NS_BYTES = XML_NS_URI.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] XMLNS_NS_BYTES = XMLNS_NS_URI.getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    private void predefine() {
        if (internConstant("", NO_URI) != NONE || internConstant(XML_NS_URI, XML_NS_BYTES) != XML_NS
                || internConstant(XMLNS_NS_URI, XMLNS_NS_BYTES) != XMLNS_NS) {
            throw new MemoryBudget.Exhausted();
        }
    }

    @Override
    public void reset() {
        super.reset();
        predefine();
    }
}
