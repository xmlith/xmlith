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
package io.github.xmlith.cli;

import io.github.xmlith.XmlErrorCode;

/**
 * Stable exit codes of {@code xmlith} (documented in docs/reference/cli.md; never renumbered, codes may only be added).
 *
 * <table>
 * <caption>exit codes</caption>
 * <tr><td>0</td><td>OK</td><td>success; output (if any) was published</td></tr>
 * <tr><td>1</td><td>INVALID</td><td>input rejected: malformed or wrongly encoded XML, prohibited DOCTYPE, schema or
 * validation errors, conversion or record-contract errors, invalid schema</td></tr>
 * <tr><td>2</td><td>USAGE</td><td>command-line error: unknown command/option, missing or bad value, invalid or
 * unsupported query/transform expression, output that aliases the input</td></tr>
 * <tr><td>3</td><td>IO</td><td>input cannot be read, output cannot be written or published (including an existing
 * output without {@code --overwrite})</td></tr>
 * <tr><td>4</td><td>LIMIT</td><td>a configured resource limit was exceeded</td></tr>
 * <tr><td>5</td><td>INTERNAL</td><td>unexpected internal error (a bug: please report)</td></tr>
 * <tr><td>6</td><td>UNAVAILABLE</td><td>the requested optional module/provider (XSLT provider, Arrow/Parquet adapter)
 * is not on the classpath</td></tr>
 * <tr><td>130</td><td>CANCELLED</td><td>cancelled (SIGINT / Ctrl-C) before the commit point: nothing was published. A
 * signal that arrives after publication still ends the process with 130 (the output is then complete); see
 * docs/reference/cli.md "Cancellation"</td></tr>
 * </table>
 */
final class ExitCodes {
    static final int OK = 0;
    static final int INVALID = 1;
    static final int USAGE = 2;
    static final int IO = 3;
    static final int LIMIT = 4;
    static final int INTERNAL = 5;
    static final int UNAVAILABLE = 6;
    static final int CANCELLED = 130;

    private ExitCodes() {
    }

    /** Exit code of a library failure. Exhaustive over categories (a new category fails compilation), with overrides. */
    static int of(XmlErrorCode code) {
        switch (code) {
            // expressions and options given on the command line
            case QUERY_INVALID, QUERY_UNSUPPORTED, QUERY_VARIABLE, QUERY_REQUIRES_INDEX, TRANSFORM_INVALID, TRANSFORM_UNSUPPORTED,
                    OUTPUT_ALIASES_INPUT:
                return USAGE;
            // too many validation errors means: the document is invalid
            case VALIDATION_ERROR_LIMIT:
                return INVALID;
            // a corrupt gzip stream is rejected input, not an I/O failure
            case COMPRESSED_INPUT_INVALID:
                return INVALID;
            // engine invariants
            case INDEX_CLOSED, INDEX_FOREIGN_NODE, TRANSFORM_INTERNAL:
                return INTERNAL;
            default:
                break;
        }
        return of(code.category());
    }

    /** Exit code of a failure category (provider bridges report categories with their own stable codes). */
    static int of(io.github.xmlith.XmlErrorCategory category) {
        return switch (category) {
            case MALFORMED_XML, INVALID_ENCODING, NAMESPACE_ERROR, SECURITY_POLICY, UNSUPPORTED_FEATURE, CONVERSION_ERROR,
                    PROJECTION_ERROR, BINDING_ERROR, SCHEMA_ERROR, RECORD_VALIDATION, DOCUMENT_VALIDATION, QUERY_ERROR,
                    TRANSFORM_ERROR -> INVALID;
            case LIMIT_EXCEEDED -> LIMIT;
            case SOURCE_IO, SINK_IO, OUTPUT_PUBLICATION -> IO;
            case WRITER_ERROR -> INTERNAL;
            case CANCELLED -> CANCELLED;
        };
    }

    static String name(int exit) {
        return switch (exit) {
            case OK -> "OK";
            case INVALID -> "INVALID";
            case USAGE -> "USAGE";
            case IO -> "IO";
            case LIMIT -> "LIMIT";
            case INTERNAL -> "INTERNAL";
            case UNAVAILABLE -> "UNAVAILABLE";
            case CANCELLED -> "CANCELLED";
            default -> "EXIT_" + exit;
        };
    }
}
