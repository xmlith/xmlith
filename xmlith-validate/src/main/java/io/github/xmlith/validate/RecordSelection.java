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
package io.github.xmlith.validate;

import java.util.List;
import java.util.Objects;
import io.github.xmlith.XmlName;

/**
 * What a native run validates. {@link #document()}: the document element against its global declaration
 * (whole-document validity for the native profile). {@link #records}: every element named {@code record} whose
 * ancestors are exactly {@code ancestors} (document element first; an empty local name matches any element), each
 * against the global declaration {@code record}; other content is parsed with full kernel checks only.
 */
public record RecordSelection(List<XmlName> ancestors, XmlName record) {
    public RecordSelection {
        ancestors = ancestors == null ? null : List.copyOf(ancestors);
        if ((ancestors == null) != (record == null)) {
            throw new IllegalArgumentException("ancestors and record are both set or both null");
        }
    }

    public static RecordSelection document() {
        return new RecordSelection(null, null);
    }

    public static RecordSelection records(List<XmlName> ancestors, XmlName record) {
        return new RecordSelection(Objects.requireNonNull(ancestors, "ancestors"), Objects.requireNonNull(record, "record"));
    }

    public boolean isDocument() {
        return record == null;
    }
}
