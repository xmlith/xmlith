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
package io.github.xmlith;

import java.util.Objects;

/**
 * Convenience materialization of a namespace-qualified name.
 *
 * <p>All components are non-null: no namespace and no prefix are represented by the empty
 * string. Equality of expanded names should compare {@link #namespaceUri()} and
 * {@link #localName()} only; see {@link #sameExpandedName(XmlName)}.
 */
public record XmlName(String namespaceUri, String localName, String prefix) {
    public XmlName {
        Objects.requireNonNull(namespaceUri, "namespaceUri");
        Objects.requireNonNull(localName, "localName");
        Objects.requireNonNull(prefix, "prefix");
    }

    /** Name in no namespace without prefix. */
    public static XmlName local(String localName) {
        return new XmlName("", localName, "");
    }

    public boolean sameExpandedName(XmlName other) {
        return namespaceUri.equals(other.namespaceUri) && localName.equals(other.localName);
    }

    /** Lexical qualified name ({@code prefix:local} or {@code local}). */
    public String qualifiedName() {
        return prefix.isEmpty() ? localName : prefix + ':' + localName;
    }
}
