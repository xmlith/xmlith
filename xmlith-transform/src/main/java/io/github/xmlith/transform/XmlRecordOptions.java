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
package io.github.xmlith.transform;

import java.util.Objects;

/**
 * XML record output: {@code <root><record><field>...</field>...</record>...</root>}. Field and group names
 * become element names and must be NCNames; the elements are in {@code namespaceUri} (declared on the root with
 * {@code prefix}, or as the default namespace when the prefix is empty).
 */
public record XmlRecordOptions(String rootName, String recordName, String namespaceUri, String prefix) {
    public XmlRecordOptions {
        Objects.requireNonNull(rootName, "rootName");
        Objects.requireNonNull(recordName, "recordName");
        Objects.requireNonNull(namespaceUri, "namespaceUri");
        Objects.requireNonNull(prefix, "prefix");
    }

    public static XmlRecordOptions of(String rootName, String recordName) {
        return new XmlRecordOptions(rootName, recordName, "", "");
    }
}
