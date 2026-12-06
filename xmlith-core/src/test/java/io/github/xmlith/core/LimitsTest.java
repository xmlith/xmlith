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
package io.github.xmlith.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static io.github.xmlith.core.Xml.fails;

import java.io.ByteArrayInputStream;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.testkit.NativeEvents;

/** Exact threshold and threshold+1 for every limit, in-memory and streaming. */
class LimitsTest {

    static void parses(XmlEngine e, String xml) {
        Xml.trace(e, Xml.utf8(xml));
        try (XmlCursor c = e.open(XmlSource.inputStream(new io.github.xmlith.testkit.ChunkedInputStream(Xml.utf8(xml), 5), true))) {
            NativeEvents.trace(c);
        }
    }

    static void limitFails(XmlEngine e, String xml, XmlErrorCode code, long limit) {
        XmlException x = fails(e, Xml.utf8(xml), code);
        assertEquals(XmlErrorCategory.LIMIT_EXCEEDED, x.category());
        assertEquals(limit, x.limit());
    }

    @Test
    void depth() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxDepth(3).build());
        parses(e, "<a><b><c/></b></a>");
        limitFails(e, "<a><b><c><d/></c></b></a>", XmlErrorCode.DEPTH_LIMIT, 3);
        // default 256: deep nesting is bounded, no recursion, no stack overflow
        String deep = "<a>".repeat(256) + "</a>".repeat(256);
        parses(Xml.ENGINE, deep);
        limitFails(Xml.ENGINE, "<a>".repeat(257) + "</a>".repeat(257), XmlErrorCode.DEPTH_LIMIT, 256);
        limitFails(Xml.ENGINE, "<a>".repeat(100_000), XmlErrorCode.DEPTH_LIMIT, 256);
    }

    @Test
    void attributesIncludingNamespaceDeclarations() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxAttributes(3).build());
        parses(e, "<a xmlns:p='u' x='1' p:y='2'/>");
        limitFails(e, "<a xmlns:p='u' x='1' p:y='2' z='3'/>", XmlErrorCode.ATTRIBUTE_COUNT_LIMIT, 3);
    }

    @Test
    void nameLengthInCodePoints() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxNameLength(4).build());
        parses(e, "<abcd/>");
        parses(e, "<éééé/>");      // 4 code points, 8 bytes
        parses(e, "<abcd x='1'/>");
        // qualified names count as a whole, including namespace declarations such as xmlns:a (7 code points)
        limitFails(e, "<a:bc xmlns:a='u'/>", XmlErrorCode.NAME_LENGTH_LIMIT, 4);
        limitFails(e, "<abcde/>", XmlErrorCode.NAME_LENGTH_LIMIT, 4);
        limitFails(e, "<ééééé/>", XmlErrorCode.NAME_LENGTH_LIMIT, 4);
        limitFails(e, "<a bcdef='1'/>", XmlErrorCode.NAME_LENGTH_LIMIT, 4);
    }

    @Test
    void attributeValueLengthIsDecodedUtf8Bytes() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxAttributeValueLength(4).build());
        parses(e, "<a x='abcd'/>");
        parses(e, "<a x='&amp;&amp;&lt;&gt;'/>"); // 16 raw bytes, 4 decoded
        parses(e, "<a x='éé'/>");                  // 4 bytes
        limitFails(e, "<a x='abcde'/>", XmlErrorCode.ATTRIBUTE_VALUE_LIMIT, 4);
        limitFails(e, "<a x='ééa'/>", XmlErrorCode.ATTRIBUTE_VALUE_LIMIT, 4);
    }

    @Test
    void textLengthAppliesToTextCdataCommentPi() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxTextLength(5).build());
        parses(e, "<a>12345<![CDATA[12345]]><!--12345--><?p 12345?>&#x31;2\r\n34</a>");
        limitFails(e, "<a>123456</a>", XmlErrorCode.TEXT_LENGTH_LIMIT, 5);
        limitFails(e, "<a><![CDATA[123456]]></a>", XmlErrorCode.TEXT_LENGTH_LIMIT, 5);
        limitFails(e, "<a><!--123456--></a>", XmlErrorCode.TEXT_LENGTH_LIMIT, 5);
        limitFails(e, "<a><?p 123456?></a>", XmlErrorCode.TEXT_LENGTH_LIMIT, 5);
    }

    @Test
    void textLimitCannotBeBypassedByStreamingFragmentation() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxTextLength(100_000).build());
        String big = "<a>" + "x".repeat(100_001) + "</a>";
        limitFails(e, big, XmlErrorCode.TEXT_LENGTH_LIMIT, 100_000);
        parses(e, "<a>" + "x".repeat(100_000) + "</a>");
    }

    @Test
    void distinctNames() {
        // only document names count; predefined entries ("", xml, xmlns and their URIs) do not
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxDistinctNames(3).build());
        parses(e, "<a><b/><c/><a/></a>");
        limitFails(e, "<a><b/><c/><d/></a>", XmlErrorCode.DISTINCT_NAMES_LIMIT, 3);
    }

    @Test
    void inputBytesExactThreshold() {
        String doc = "<a>xyz</a>"; // 10 bytes
        XmlEngine exact = Xml.withLimits(XmlLimits.builder().maxInputBytes(10).build());
        parses(exact, doc);
        XmlEngine under = Xml.withLimits(XmlLimits.builder().maxInputBytes(9).build());
        limitFails(under, doc, XmlErrorCode.INPUT_SIZE_LIMIT, 9);
        XmlException x = Xml.failure(() -> {
            try (XmlCursor c = under.open(XmlSource.inputStream(new ByteArrayInputStream(Xml.utf8(doc)), true))) {
                NativeEvents.trace(c);
            }
        });
        assertEquals(XmlErrorCode.INPUT_SIZE_LIMIT, x.code());
    }

    @Test
    void workingMemoryBoundsStreamingTokenSize() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxWorkingMemoryBytes(256 * 1024).build());
        String ok = "<a>" + "x".repeat(60_000) + "</a>";
        try (XmlCursor c = e.open(XmlSource.inputStream(new ByteArrayInputStream(Xml.utf8(ok)), true))) {
            NativeEvents.trace(c);
        }
        String huge = "<a>" + "x".repeat(2_000_000) + "</a>";
        XmlException x = Xml.failure(() -> {
            try (XmlCursor c = e.open(XmlSource.inputStream(new ByteArrayInputStream(Xml.utf8(huge)), true))) {
                NativeEvents.trace(c);
            }
        });
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, x.code());
        assertEquals(256 * 1024, x.limit());
    }

    @Test
    void limitMessagesDoNotLeakPayload() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxAttributeValueLength(4).build());
        XmlException x = Xml.failure(() -> Xml.trace(e, Xml.utf8("<a x='SECRET-TOKEN-123'/>")));
        org.junit.jupiter.api.Assertions.assertFalse(x.getMessage().contains("SECRET"), x.getMessage());
        XmlException y = Xml.failure(() -> Xml.trace(Xml.utf8("<SECRETNAME></OTHERSECRET>")));
        org.junit.jupiter.api.Assertions.assertFalse(y.getMessage().contains("SECRET"), y.getMessage());
        XmlException z = Xml.failure(() -> Xml.trace(Xml.utf8("<a>&SECRETENTITY;</a>")));
        org.junit.jupiter.api.Assertions.assertFalse(z.getMessage().contains("SECRET"), z.getMessage());
    }
}
