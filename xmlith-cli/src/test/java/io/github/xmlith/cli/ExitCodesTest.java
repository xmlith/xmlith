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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.EnumMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;

/** The documented exit-code table (docs/reference/cli.md) over every library error code. */
class ExitCodesTest {
    private static final Map<XmlErrorCategory, Integer> BY_CATEGORY = new EnumMap<>(Map.ofEntries(
            Map.entry(XmlErrorCategory.MALFORMED_XML, 1), Map.entry(XmlErrorCategory.INVALID_ENCODING, 1),
            Map.entry(XmlErrorCategory.NAMESPACE_ERROR, 1), Map.entry(XmlErrorCategory.SECURITY_POLICY, 1),
            Map.entry(XmlErrorCategory.UNSUPPORTED_FEATURE, 1), Map.entry(XmlErrorCategory.CONVERSION_ERROR, 1),
            Map.entry(XmlErrorCategory.PROJECTION_ERROR, 1), Map.entry(XmlErrorCategory.BINDING_ERROR, 1),
            Map.entry(XmlErrorCategory.SCHEMA_ERROR, 1), Map.entry(XmlErrorCategory.RECORD_VALIDATION, 1),
            Map.entry(XmlErrorCategory.DOCUMENT_VALIDATION, 1), Map.entry(XmlErrorCategory.QUERY_ERROR, 1),
            Map.entry(XmlErrorCategory.TRANSFORM_ERROR, 1), Map.entry(XmlErrorCategory.LIMIT_EXCEEDED, 4),
            Map.entry(XmlErrorCategory.SOURCE_IO, 3), Map.entry(XmlErrorCategory.SINK_IO, 3),
            Map.entry(XmlErrorCategory.OUTPUT_PUBLICATION, 3), Map.entry(XmlErrorCategory.WRITER_ERROR, 5),
            Map.entry(XmlErrorCategory.CANCELLED, 130)));

    private static final Map<XmlErrorCode, Integer> OVERRIDES = Map.ofEntries(
            Map.entry(XmlErrorCode.QUERY_INVALID, 2), Map.entry(XmlErrorCode.QUERY_UNSUPPORTED, 2),
            Map.entry(XmlErrorCode.QUERY_VARIABLE, 2), Map.entry(XmlErrorCode.QUERY_REQUIRES_INDEX, 2),
            Map.entry(XmlErrorCode.TRANSFORM_INVALID, 2), Map.entry(XmlErrorCode.TRANSFORM_UNSUPPORTED, 2),
            Map.entry(XmlErrorCode.OUTPUT_ALIASES_INPUT, 2), Map.entry(XmlErrorCode.VALIDATION_ERROR_LIMIT, 1),
            Map.entry(XmlErrorCode.COMPRESSED_INPUT_INVALID, 1), Map.entry(XmlErrorCode.INDEX_CLOSED, 5),
            Map.entry(XmlErrorCode.INDEX_FOREIGN_NODE, 5), Map.entry(XmlErrorCode.TRANSFORM_INTERNAL, 5));

    @Test
    void everyCategoryHasAnExplicitExitCode() {
        for (XmlErrorCategory c : XmlErrorCategory.values()) {
            assertNotNull(BY_CATEGORY.get(c), "test table misses category " + c);
        }
    }

    @Test
    void everyErrorCodeMapsAsDocumented() {
        for (XmlErrorCode code : XmlErrorCode.values()) {
            int expected = OVERRIDES.getOrDefault(code, BY_CATEGORY.get(code.category()));
            assertEquals(expected, ExitCodes.of(code), code.name());
        }
    }

    @Test
    void keyExamplesPinned() {
        assertEquals(ExitCodes.INVALID, ExitCodes.of(XmlErrorCode.MISMATCHED_END_TAG));
        assertEquals(ExitCodes.INVALID, ExitCodes.of(XmlErrorCode.DOCTYPE_PROHIBITED));
        assertEquals(ExitCodes.IO, ExitCodes.of(XmlErrorCode.OUTPUT_EXISTS));
        assertEquals(ExitCodes.IO, ExitCodes.of(XmlErrorCode.SOURCE_IO_ERROR));
        assertEquals(ExitCodes.LIMIT, ExitCodes.of(XmlErrorCode.DEPTH_LIMIT));
        assertEquals(ExitCodes.LIMIT, ExitCodes.of(XmlErrorCode.OUTPUT_STAGING_LIMIT));
        assertEquals(ExitCodes.CANCELLED, ExitCodes.of(XmlErrorCode.CANCELLED));
        assertEquals("UNAVAILABLE", ExitCodes.name(6));
    }
}
