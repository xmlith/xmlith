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

import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/** Error construction for the query compiler and runtime. */
public final class QueryErrors {
    private QueryErrors() {
    }

    /** A compile error located at a character position of the expression text. */
    public static XmlException at(XmlErrorCode code, String text, int pos, String msg) {
        String shown = text.length() > 200 ? text.substring(0, 200) + "…" : text;
        return new XmlException(code, "PathExpr v2 \"" + shown + "\" at " + Math.max(0, pos) + ": " + msg, XmlLocation.UNKNOWN);
    }

    public static XmlException limit(XmlErrorCode code, String text, int pos, String msg, long limit) {
        String shown = text.length() > 200 ? text.substring(0, 200) + "…" : text;
        return new XmlException(code, "PathExpr v2 \"" + shown + "\" at " + Math.max(0, pos) + ": " + msg, XmlLocation.UNKNOWN,
                limit, null);
    }

    public static XmlException run(XmlErrorCode code, String msg, XmlLocation loc) {
        return new XmlException(code, msg, loc == null ? XmlLocation.UNKNOWN : loc);
    }
}
