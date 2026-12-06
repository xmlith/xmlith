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
package io.github.xmlith.stax;

import javax.xml.stream.Location;
import javax.xml.stream.XMLStreamException;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/** Shared helpers: exception translation and locations. */
final class Stax {
    private Stax() {
    }

    static XMLStreamException translate(XmlException e) {
        ExplicitEncoding.RawLimitExceeded raw = ExplicitEncoding.rawLimit(e);
        if (raw != null) { // the explicit-encoding byte limit, surfaced through the decoding Reader
            XmlException limit = new XmlException(io.github.xmlith.XmlErrorCode.INPUT_SIZE_LIMIT, raw.getMessage(), e.location(),
                    raw.limit, raw);
            return new XMLStreamException(limit.getMessage(), location(e.location(), null), limit);
        }
        return new XMLStreamException(e.getMessage(), location(e.location(), null), e);
    }

    static Location location(XmlLocation l, String systemId) {
        long off = l.byteOffset();
        return new Location() {
            @Override
            public int getLineNumber() {
                return l.line() > Integer.MAX_VALUE ? -1 : (int) l.line();
            }

            @Override
            public int getColumnNumber() {
                return l.column() > Integer.MAX_VALUE ? -1 : (int) l.column();
            }

            @Override
            public int getCharacterOffset() {
                return off > Integer.MAX_VALUE ? -1 : (int) off;
            }

            @Override
            public String getPublicId() {
                return null;
            }

            @Override
            public String getSystemId() {
                return systemId;
            }

            @Override
            public String toString() {
                return "[line " + getLineNumber() + ", column " + getColumnNumber() + ", offset " + off + "]";
            }
        };
    }
}
