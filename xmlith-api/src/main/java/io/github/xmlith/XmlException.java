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
 * Failure raised by parsing, conversion or writing.
 *
 * <p>Unchecked by design. Messages are sanitized: they never contain raw input
 * payload, only codes, limits, offsets and engine-generated descriptions. A limit failure
 * carries the configured limit in {@link #limit()}.
 */
public class XmlException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final XmlErrorCode code;
    private final XmlLocation location;
    private final long limit;

    public XmlException(XmlErrorCode code, String message, XmlLocation location) {
        this(code, message, location, -1, null);
    }

    public XmlException(XmlErrorCode code, String message, XmlLocation location, long limit, Throwable cause) {
        super(format(code, message, location), cause);
        this.code = Objects.requireNonNull(code, "code");
        this.location = location == null ? XmlLocation.UNKNOWN : location;
        this.limit = limit;
    }

    private static String format(XmlErrorCode code, String message, XmlLocation location) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(code.category()).append('/').append(code);
        if (message != null && !message.isEmpty()) {
            sb.append(": ").append(message);
        }
        if (location != null && location.byteOffset() >= 0) {
            sb.append(' ').append(location);
        }
        return sb.toString();
    }

    public XmlErrorCode code() {
        return code;
    }

    public XmlErrorCategory category() {
        return code.category();
    }

    public XmlLocation location() {
        return location;
    }

    /** The configured limit that was exceeded, or -1 if this is not a limit failure. */
    public long limit() {
        return limit;
    }
}
