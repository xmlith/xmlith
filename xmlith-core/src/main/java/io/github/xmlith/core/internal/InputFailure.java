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

import java.io.IOException;
import io.github.xmlith.XmlErrorCode;

/**
 * A document-level failure detected below the parser (encoding errors, raw input limit) carried
 * through {@link ByteInput#read}; the parser converts it into an {@code XmlException} with this
 * code. {@code offset} is the offset in the original input (bytes, or chars for Reader input).
 */
public final class InputFailure extends IOException {
    final XmlErrorCode code;
    final long offset;
    final long limit;

    InputFailure(XmlErrorCode code, String message, long offset, long limit) {
        super(message, null);
        this.code = code;
        this.offset = offset;
        this.limit = limit;
    }

    /** The engine error code of this input failure. */
    public XmlErrorCode code() {
        return code;
    }

    public long limitValue() {
        return limit;
    }
}
