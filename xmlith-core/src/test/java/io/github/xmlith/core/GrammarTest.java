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

import static io.github.xmlith.core.Xml.fails;
import static io.github.xmlith.core.Xml.ok;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;

/** Grammar obligations for the SECURE_XML10 profile; each case also runs 1-byte chunked. */
class GrammarTest {

    @Nested
    class Documents {
        @Test
        void minimal() {
            ok("<a/>", "S {}a", "E {}a");
            ok("<a></a>", "S {}a", "E {}a");
        }

        @Test
        void declarationVariants() {
            ok("<?xml version=\"1.0\"?><a/>", "S {}a", "E {}a");
            ok("<?xml version='1.0' encoding='utf-8'?><a/>", "S {}a", "E {}a");
            ok("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><a/>", "S {}a", "E {}a");
            ok("<?xml version=\"1.0\" standalone='no' ?>\n<a/>", "S {}a", "E {}a");
            ok("<?xml\tversion = \"1.0\"\r\n?><a/>", "S {}a", "E {}a");
        }

        @Test
        void bom() {
            byte[] b = Xml.utf8("<a/>");
            byte[] withBom = new byte[b.length + 3];
            withBom[0] = (byte) 0xEF;
            withBom[1] = (byte) 0xBB;
            withBom[2] = (byte) 0xBF;
            System.arraycopy(b, 0, withBom, 3, b.length);
            org.junit.jupiter.api.Assertions.assertEquals(Xml.trace(b), Xml.trace(withBom));
        }

        @Test
        void prologAndEpilogMisc() {
            ok("<!-- c --><?pi data?>\n<a/>\n<!--e--><?q?>  ", "C  c ", "P pi data", "S {}a", "E {}a", "C e", "P q ");
        }

        @Test
        void invalidDeclarations() {
            fails("<?xml?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
            fails("<?xml encoding=\"UTF-8\"?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
            fails("<?xml version=\"1.0\" standalone=\"maybe\"?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
            fails("<?xml version=\"1.0\"encoding=\"UTF-8\"?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
            fails("<?xml version=\"1.0\" standalone=\"yes\" encoding=\"UTF-8\"?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
            fails("<?xml version=\"2.0\"?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
            fails("<?xml version=\"1.0\" encoding=\"1UTF\"?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
            fails(" <?xml version=\"1.0\"?><a/>", XmlErrorCode.MISPLACED_XML_DECLARATION);
            fails("<a/><?xml version=\"1.0\"?>", XmlErrorCode.MISPLACED_XML_DECLARATION);
        }

        /** Regression (W3C x-rmt-008b): XML 1.0 5th ed. 2.8 - other 1.x versions are processed as 1.0. */
        @Test
        void otherOneDotVersionsAreProcessedAsOneDotZero() {
            ok("<?xml version=\"1.7\"?><a/>", "S {}a", "E {}a");
            ok("<?xml version='1.10'?><a/>", "S {}a", "E {}a");
            ok("<?xml version='1.01'?><a/>", "S {}a", "E {}a");
            fails("<?xml version=\"1.\"?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
            fails("<?xml version=\"1.x\"?><a/>", XmlErrorCode.INVALID_XML_DECLARATION);
        }

        @Test
        void unsupportedVersionsAndEncodingsAreExplicit() {
            // Contract (supersedes the UTF-8-only assertions): supported encodings are parsed, everything
            // else is rejected explicitly, contradictions are ENCODING_MISMATCH. Full matrix: EncodingTest.
            fails("<?xml version=\"1.1\"?><a/>", XmlErrorCode.UNSUPPORTED_XML_VERSION);
            fails("<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><a/>", XmlErrorCode.UNSUPPORTED_ENCODING);
            fails("<?xml version=\"1.0\" encoding=\"UTF-7\"?><a/>", XmlErrorCode.UNSUPPORTED_ENCODING);
            fails("<?xml version=\"1.0\" encoding=\"UTF-16\"?><a/>", XmlErrorCode.ENCODING_MISMATCH);
            fails(new byte[]{0, 0, (byte) 0xFE, (byte) 0xFF, 0, 0, 0, '<'}, XmlErrorCode.UNSUPPORTED_ENCODING);
            fails(new byte[]{0x4C, 0x6F, (byte) 0xA7, (byte) 0x94}, XmlErrorCode.UNSUPPORTED_ENCODING);
            fails(new byte[]{0, '<', 0, 'a', 0, '/', 0, '>'}, XmlErrorCode.UNSUPPORTED_ENCODING); // UTF-16 without BOM or declaration
            ok("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><a/>", "S {}a", "E {}a");
        }

        @Test
        void doctypeIsProhibited() {
            fails("<!DOCTYPE a><a/>", XmlErrorCode.DOCTYPE_PROHIBITED);
            fails("<?xml version=\"1.0\"?>\n<!DOCTYPE a [<!ENTITY e \"x\">]><a>&e;</a>", XmlErrorCode.DOCTYPE_PROHIBITED);
            fails("<!DOCTYPE a SYSTEM \"file:///etc/passwd\"><a/>", XmlErrorCode.DOCTYPE_PROHIBITED);
        }

        @Test
        void rootStructure() {
            fails("", XmlErrorCode.NO_ROOT_ELEMENT);
            fails("   ", XmlErrorCode.NO_ROOT_ELEMENT);
            fails("<!-- only -->", XmlErrorCode.NO_ROOT_ELEMENT);
            fails("<a/><b/>", XmlErrorCode.MULTIPLE_ROOTS);
            fails("<a/>x", XmlErrorCode.CONTENT_OUTSIDE_ROOT);
            fails("x<a/>", XmlErrorCode.CONTENT_OUTSIDE_ROOT);
            fails("<a/>&amp;", XmlErrorCode.CONTENT_OUTSIDE_ROOT);
            fails("<a/><![CDATA[x]]>", XmlErrorCode.CONTENT_OUTSIDE_ROOT);
            fails("</a>", XmlErrorCode.MALFORMED_END_TAG);
            fails("<a>", XmlErrorCode.UNCLOSED_ELEMENT);
            fails("<a><b></b>", XmlErrorCode.UNCLOSED_ELEMENT);
            fails("<a>text", XmlErrorCode.UNCLOSED_ELEMENT);
        }
    }

    @Nested
    class Elements {
        @Test
        void nestingAndMixedContent() {
            ok("<a>x<b>y</b>z<c/>w</a>", "S {}a", "T x", "S {}b", "T y", "E {}b", "T z", "S {}c", "E {}c", "T w", "E {}a");
        }

        @Test
        void whitespaceInsideRootIsPreserved() {
            ok("<a>\n  <b/> \t</a>", "S {}a", "T \\n  ", "S {}b", "E {}b", "T  \\t", "E {}a");
        }

        @Test
        void tagWhitespace() {
            ok("<a\n\tx = '1'\r\n y=\"2\" ></a >", "S {}a {}x=\"1\" {}y=\"2\"", "E {}a");
            ok("<a x='1'/>", "S {}a {}x=\"1\"", "E {}a");
        }

        @Test
        void endTagMustMatchLexically() {
            fails("<a></b>", XmlErrorCode.MISMATCHED_END_TAG);
            fails("<a></ab>", XmlErrorCode.MISMATCHED_END_TAG);
            fails("<ab></a>", XmlErrorCode.MISMATCHED_END_TAG);
            fails("<a><b></a></b>", XmlErrorCode.MISMATCHED_END_TAG);
            // same expanded name, different prefix: still a mismatch
            fails("<p:a xmlns:p='u' xmlns:q='u'></q:a>", XmlErrorCode.MISMATCHED_END_TAG);
            fails("<a></a x>", XmlErrorCode.MALFORMED_END_TAG);
            fails("<a></a", XmlErrorCode.UNEXPECTED_EOF);
        }

        @Test
        void malformedStartTags() {
            fails("<a x='1'y='2'/>", XmlErrorCode.MALFORMED_START_TAG);
            fails("<a x/>", XmlErrorCode.MALFORMED_START_TAG);
            fails("<a x=1/>", XmlErrorCode.MALFORMED_ATTRIBUTE_VALUE);
            fails("<a x='1/>", XmlErrorCode.UNEXPECTED_EOF);
            fails("<a / >", XmlErrorCode.MALFORMED_START_TAG);
            fails("< a/>", XmlErrorCode.INVALID_NAME);
            fails("<1a/>", XmlErrorCode.INVALID_NAME);
            fails("<a", XmlErrorCode.UNEXPECTED_EOF);
            fails("<a x='<'/>", XmlErrorCode.LT_IN_ATTRIBUTE_VALUE);
            fails("<a x='1' x='2'/>", XmlErrorCode.DUPLICATE_ATTRIBUTE);
        }

        @Test
        void namesUseXmlRangesNotJavaIdentifiers() {
            ok("<é_.-·a/>", "S {}é_.-·a", "E {}é_.-·a");
            ok("<日本語 属性='v'/>", "S {}日本語 {}属性=\"v\"", "E {}日本語");
            ok("<_/>", "S {}_", "E {}_");
            fails("<a$/>", XmlErrorCode.MALFORMED_START_TAG);   // '$' is a Java identifier char, not a NameChar
            fails("<·a/>", XmlErrorCode.INVALID_NAME);          // U+00B7 is NameChar but not NameStartChar
            fails("<̀a/>", XmlErrorCode.INVALID_NAME);     // combining mark cannot start a name
            fails("<a×/>", XmlErrorCode.MALFORMED_START_TAG); // U+00D7 multiplication sign excluded
        }
    }

    @Nested
    class CharacterData {
        @Test
        void predefinedEntitiesAndCharacterReferences() {
            ok("<a>&lt;&gt;&amp;&apos;&quot;</a>", "S {}a", "T <>&'\"", "E {}a");
            ok("<a>&#65;&#x42;&#x0043;&#0000068;&#x1F600;</a>", "S {}a", "T ABCD😀", "E {}a");
            ok("<a x='&#x9;&#xA;&#xD;&lt;'/>", "S {}a {}x=\"\\t\\n\\r<\"", "E {}a");
        }

        @Test
        void referencesAreExpandedExactlyOnce() {
            ok("<a>&amp;lt;</a>", "S {}a", "T &lt;", "E {}a");
            ok("<a>&#38;#60;</a>", "S {}a", "T &#60;", "E {}a");
        }

        @Test
        void invalidReferences() {
            fails("<a>&foo;</a>", XmlErrorCode.UNDECLARED_ENTITY);
            fails("<a>&amp</a>", XmlErrorCode.MALFORMED_REFERENCE);
            fails("<a>& amp;</a>", XmlErrorCode.MALFORMED_REFERENCE);
            fails("<a>&;</a>", XmlErrorCode.MALFORMED_REFERENCE);
            fails("<a>&#;</a>", XmlErrorCode.MALFORMED_REFERENCE);
            fails("<a>&#x;</a>", XmlErrorCode.MALFORMED_REFERENCE);
            fails("<a>&#X41;</a>", XmlErrorCode.MALFORMED_REFERENCE);
            fails("<a>&#65a;</a>", XmlErrorCode.MALFORMED_REFERENCE);
            fails("<a>&#0;</a>", XmlErrorCode.INVALID_CHARACTER_REFERENCE);
            fails("<a>&#x1;</a>", XmlErrorCode.INVALID_CHARACTER_REFERENCE);
            fails("<a>&#xD800;</a>", XmlErrorCode.INVALID_CHARACTER_REFERENCE);
            fails("<a>&#xFFFE;</a>", XmlErrorCode.INVALID_CHARACTER_REFERENCE);
            fails("<a>&#x110000;</a>", XmlErrorCode.INVALID_CHARACTER_REFERENCE);
            fails("<a>&#99999999999999999999;</a>", XmlErrorCode.INVALID_CHARACTER_REFERENCE);
            fails("<a x='&bogus;'/>", XmlErrorCode.UNDECLARED_ENTITY);
        }

        @Test
        void lineEndNormalization() {
            ok("<a>1\r\n2\r3\n4\r\r\n5</a>", "S {}a", "T 1\\n2\\n3\\n4\\n\\n5", "E {}a");
            ok("<a><![CDATA[x\r\ny\rz]]></a>", "S {}a", "T x\\ny\\nz", "E {}a");
            ok("<a><!--x\r\ny--></a>", "S {}a", "C x\\ny", "E {}a");
            ok("<a><?p x\r\ny?></a>", "S {}a", "P p x\\ny", "E {}a");
            // a character reference to CR is not normalized
            ok("<a>&#13;&#10;</a>", "S {}a", "T \\r\\n", "E {}a");
        }

        @Test
        void attributeValueNormalization() {
            ok("<a x=' a\tb\nc\r\nd\re  '/>", "S {}a {}x=\" a b c d e  \"", "E {}a");
            ok("<a x=\"it's\" y='say \"hi\"'/>", "S {}a {}x=\"it's\" {}y=\"say \"hi\"\"", "E {}a");
        }

        /** Regression (found by WriterTest round trip on C06): '&' is literal in raw sections that need CR normalization. */
        @Test
        void ampersandIsLiteralInRawSectionsWithLineEnds() {
            ok("<a><![CDATA[x & y;\r\nz &amp;]]></a>", "S {}a", "T x & y;\\nz &amp;", "E {}a");
            ok("<a><!-- x & y;\r\n --></a>", "S {}a", "C  x & y;\\n ", "E {}a");
            ok("<a><?p x & y;\r\n?></a>", "S {}a", "P p x & y;\\n", "E {}a");
        }

        @Test
        void cdataEndInTextIsInvalid() {
            fails("<a>]]></a>", XmlErrorCode.CDATA_END_IN_TEXT);
            fails("<a>x]]>y</a>", XmlErrorCode.CDATA_END_IN_TEXT);
            ok("<a>]] ></a>", "S {}a", "T ]] >", "E {}a");
            ok("<a>]]&gt;</a>", "S {}a", "T ]]>", "E {}a");
            ok("<a>]&#93;></a>", "S {}a", "T ]]>", "E {}a");
        }

        @Test
        void cdataSections() {
            ok("<a><![CDATA[<x>&amp;]]]]><![CDATA[>]]></a>", "S {}a", "T <x>&amp;]]>", "E {}a");
            ok("<a>x<![CDATA[]]>y</a>", "S {}a", "T xy", "E {}a");
            fails("<a><![CDATA[x</a>", XmlErrorCode.UNEXPECTED_EOF);
            fails("<a><![CDATAx]]></a>", XmlErrorCode.MALFORMED_MARKUP);
        }

        @Test
        void comments() {
            ok("<a><!----></a>", "S {}a", "C ", "E {}a");
            ok("<a><!-- - x - --></a>", "S {}a", "C  - x - ", "E {}a");
            fails("<a><!-- a -- b --></a>", XmlErrorCode.MALFORMED_COMMENT);
            fails("<a><!-- a ---></a>", XmlErrorCode.MALFORMED_COMMENT);
            fails("<a><!- x --></a>", XmlErrorCode.MALFORMED_MARKUP);
            fails("<a><!-- x </a>", XmlErrorCode.UNEXPECTED_EOF);
        }

        @Test
        void processingInstructions() {
            ok("<a><?t?></a>", "S {}a", "P t ", "E {}a");
            ok("<a><?t   d ?x? ?></a>", "S {}a", "P t d ?x? ", "E {}a");
            ok("<a><?xml-stylesheet href='x'?></a>", "S {}a", "P xml-stylesheet href='x'", "E {}a");
            fails("<a><?XML x?></a>", XmlErrorCode.RESERVED_PI_TARGET);
            fails("<a><?Xml?></a>", XmlErrorCode.RESERVED_PI_TARGET);
            fails("<a><?t-x?></a><?tx", XmlErrorCode.UNEXPECTED_EOF);
            fails("<a><?tx/?></a>", XmlErrorCode.MALFORMED_PI);
            fails("<a><?p:t x?></a>", XmlErrorCode.INVALID_QNAME);
            fails("<a><? t?></a>", XmlErrorCode.INVALID_NAME);
        }

        @Test
        void forbiddenCharacters() {
            fails("<a>\u0001</a>", XmlErrorCode.INVALID_CHARACTER);
            fails("<a>\u0000</a>", XmlErrorCode.INVALID_CHARACTER);
            fails("<a x='\u001F'/>", XmlErrorCode.INVALID_CHARACTER);
            fails("<a><!--\u0008--></a>", XmlErrorCode.INVALID_CHARACTER);
            fails("<a>￾</a>", XmlErrorCode.INVALID_CHARACTER);
            fails("<a>￿</a>", XmlErrorCode.INVALID_CHARACTER);
            ok("<a>\u007F\u0085﷐�</a>", "S {}a", "T \u007F\u0085﷐�", "E {}a"); // discouraged but legal
        }
    }
}
