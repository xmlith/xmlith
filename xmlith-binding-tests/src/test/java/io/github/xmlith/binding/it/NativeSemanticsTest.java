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
package io.github.xmlith.binding.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.BindingOptions;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.Nillable;
import io.github.xmlith.binding.RecordStream;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.binding.it.model.Address;
import io.github.xmlith.binding.it.model.AllTypes;
import io.github.xmlith.binding.it.model.Customer;
import io.github.xmlith.binding.it.model.Defaults;
import io.github.xmlith.binding.it.model.Empty;
import io.github.xmlith.binding.it.model.Kind;
import io.github.xmlith.binding.it.model.Lenient;
import io.github.xmlith.binding.it.model.Line;
import io.github.xmlith.binding.it.model.Node;
import io.github.xmlith.binding.it.model.Order;
import io.github.xmlith.binding.it.model.Price;
import io.github.xmlith.binding.it.model.Spaces;
import io.github.xmlith.core.XmlEngine;

/** Native mapping semantics: every advertised mapping, read and write, and every binding error. */
class NativeSemanticsTest {
    static final CodecRegistry REG = CodecRegistry.load(NativeSemanticsTest.class.getClassLoader());
    static final XmlBinder B = XmlBinder.of(XmlEngine.secure(), REG);
    static final String XSI = "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'";

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static String s(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    static <T> T read(String xml, Class<T> t) {
        return B.read(b(xml), t);
    }

    static <T> T roundTrip(T v, Class<T> t) {
        return B.read(B.writeBytes(v, t), t);
    }

    static XmlErrorCode code(Runnable r) {
        return assertThrows(XmlException.class, r::run).code();
    }

    static final String ORDER_OK = "<order xmlns='urn:orders' id='o1' kind='express'><customer id='c1'><name>Ann</name>"
            + "<address><street>1 Main</street><city>X</city></address></customer><lines><line sku='a' qty='2'><price>1.50</price></line>"
            + "<line sku='b' qty='1'><price>3</price><note>n</note></line></lines><shipped>2026-11-28</shipped></order>";

    @Test
    void registryHasEveryGeneratedCodec() {
        // the exact set (not a count): a model added or lost names itself (CorpusRow, broke a bare count)
        java.util.Set<String> types = new java.util.TreeSet<>();
        REG.codecs().forEach(c -> types.add(c.type().getName()));
        String m = "io.github.xmlith.binding.it.model.";
        String j = "io.github.xmlith.binding.it.jakarta.";
        assertEquals(new java.util.TreeSet<>(List.of(m + "Address", m + "AllTypes", m + "CorpusRow", m + "Customer", m + "Defaults",
                m + "Empty", m + "Lenient", m + "Line", m + "Node", m + "Order", m + "Price", m + "Spaces", j + "Item", j + "Note",
                j + "Shop")), types, "12 native model codecs + 3 Jakarta model codecs on this classpath");
        assertEquals(15, REG.codecs().size(), "one codec per type");
        assertEquals(Order.class, REG.codecForRoot(new XmlName("urn:orders", "order", "x")).type());
    }

    @Test
    void allSimpleTypesRoundTripAsElementsAndAttributes() {
        OffsetDateTime odt = OffsetDateTime.of(2026, 11, 28, 10, 15, 30, 123_000_000, ZoneOffset.ofHours(-5));
        AllTypes v = new AllTypes("s<&>\"'\t\r\n", true, (byte) -128, (short) 32767, Integer.MIN_VALUE, Long.MAX_VALUE, 1.5f, -0.0,
                new BigInteger("123456789012345678901234567890"), new BigDecimal("-0.000100"), LocalDate.of(1, 1, 1),
                LocalDateTime.of(9999, 12, 31, 23, 59, 59), odt, Kind.EXPRESS,
                false, (byte) 1, (short) -2, 3, -4, Float.NaN, Double.NEGATIVE_INFINITY,
                "😀 x", false, (byte) 0, (short) 0, 0, 0L, Float.MIN_VALUE, Double.MAX_VALUE, BigInteger.ZERO,
                new BigDecimal("1000.0"), LocalDate.of(2026, 2, 28), LocalDateTime.of(2026, 1, 1, 0, 0), odt.withOffsetSameInstant(ZoneOffset.UTC),
                Kind.PICKUP);
        AllTypes r = roundTrip(v, AllTypes.class);
        assertEquals(v.aString(), r.aString(), "attribute whitespace and markup characters survive (CR/TAB/LF as references)");
        assertEquals(v, r);
        assertEquals("1000", io.github.xmlith.binding.spi.Values.format(new BigDecimal("1E+3")), "BigDecimal written as plain string");
        // optional wrappers absent: null; required primitives present
        AllTypes min = read("<all xmlns='urn:all'><pBoolean>1</pBoolean><pByte>1</pByte><pShort>1</pShort><pInt>1</pInt><pLong>1</pLong>"
                + "<pFloat>INF</pFloat><pDouble>-1e-3</pDouble></all>", AllTypes.class);
        assertTrue(min.pBoolean());
        assertEquals(Float.POSITIVE_INFINITY, min.pFloat());
        assertNull(min.eString());
        assertNull(min.aInt());
        assertNull(min.eKind());
    }

    @Test
    void convertersAreTheKernelProfileWithoutCoercion() {
        String pre = "<all xmlns='urn:all'><pBoolean>true</pBoolean><pByte>1</pByte><pShort>1</pShort><pInt>";
        String post = "</pInt><pLong>1</pLong><pFloat>1</pFloat><pDouble>1</pDouble></all>";
        assertEquals(7, read(pre + " 7 \n" + post, AllTypes.class).pInt(), "XML whitespace around numbers is collapsed");
        assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, code(() -> read(pre + "1.0" + post, AllTypes.class)));
        assertEquals(XmlErrorCode.NUMERIC_OVERFLOW, code(() -> read(pre + "2147483648" + post, AllTypes.class)));
        assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, code(() -> read(pre + post, AllTypes.class)), "empty is not 0");
        assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, code(() -> read(pre.replace(">true<", ">yes<") + "1" + post, AllTypes.class)));
        assertEquals(XmlErrorCode.NUMERIC_OVERFLOW, code(() -> read(pre.replace("<pByte>1", "<pByte>128") + "1" + post, AllTypes.class)));
        XmlException loc = assertThrows(XmlException.class, () -> read(pre + "x" + post, AllTypes.class));
        assertTrue(loc.location().byteOffset() > 0, "conversion errors carry the element location: " + loc.location());
        assertEquals(XmlErrorCode.BIND_INVALID_ENUM, code(() -> read("<all xmlns='urn:all' aKind='STANDARD'/>", AllTypes.class)),
                "enum lexical forms are exact (STANDARD is written 'standard')");
    }

    @Test
    void nestedListsAndPojoProperties() {
        Order o = read(ORDER_OK, Order.class);
        assertEquals("o1", o.id);
        assertEquals(Kind.EXPRESS, o.kind);
        assertEquals(new Customer("c1", "Ann", new Address("1 Main", "X", null), null), o.customer);
        assertEquals(List.of(new Line("a", 2, new BigDecimal("1.50"), null), new Line("b", 1, new BigDecimal("3"), "n")), o.lines);
        assertEquals(LocalDate.of(2026, 11, 28), o.shipped);
        assertNull(o.discount, "absent nillable: null reference");
        assertEquals(List.of(), o.tags, "unwrapped list absent: empty list");
        assertNull(o.getComment());
        assertNull(o.cache);
        Order back = roundTrip(o, Order.class);
        assertEquals(s(B.writeBytes(o, Order.class)), s(B.writeBytes(back, Order.class)));
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><order xmlns=\"urn:orders\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" id=\"o1\" kind=\"express\"><customer id=\"c1\">"
                + "<name>Ann</name><address><street>1 Main</street><city>X</city></address></customer><lines><line sku=\"a\" qty=\"2\">"
                + "<price>1.50</price></line><line sku=\"b\" qty=\"1\"><price>3</price><note>n</note></line></lines>"
                + "<shipped>2026-11-28</shipped></order>", s(B.writeBytes(o, Order.class)));
    }

    @Test
    void absentEmptyAndNilStayDistinct() {
        String head = "<order xmlns='urn:orders' " + XSI + " id='o'><customer id='c'><name>N</name></customer><lines><line sku='a' qty='1'>"
                + "<price>1</price></line></lines>";
        Order absent = read(head + "</order>", Order.class);
        Order nil = read(head + "<discount xsi:nil='true'/></order>", Order.class);
        Order value = read(head + "<discount>0.5</discount></order>", Order.class);
        Order notNil = read(head + "<discount xsi:nil='false'>2</discount></order>", Order.class);
        assertNull(absent.discount);
        assertTrue(nil.discount.isNil());
        assertEquals(Nillable.of(new BigDecimal("0.5")), value.discount);
        assertEquals(Nillable.of(new BigDecimal("2")), notNil.discount);
        assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, code(() -> read(head + "<discount/></order>", Order.class)), "empty decimal is not nil");
        assertEquals(XmlErrorCode.BIND_NIL, code(() -> read(head + "<discount xsi:nil='true'>1</discount></order>", Order.class)));
        assertEquals(XmlErrorCode.BIND_NIL, code(() -> read(head + "<discount xsi:nil='maybe'/></order>", Order.class)));
        assertEquals(XmlErrorCode.BIND_NIL, code(() -> read(head + "<shipped xsi:nil='true'/></order>", Order.class)), "not nillable");
        // written forms
        assertTrue(s(B.writeBytes(nil, Order.class)).contains("<discount xsi:nil=\"true\"/>"), "xsi declared once on the root");
        assertFalse(s(B.writeBytes(absent, Order.class)).contains("discount"));
        assertTrue(roundTrip(nil, Order.class).discount.isNil());
        // empty string vs absent string
        Order emptyComment = read(head + "<comment/></order>", Order.class);
        assertEquals("", emptyComment.getComment());
        assertEquals("", roundTrip(emptyComment, Order.class).getComment());
        assertNull(roundTrip(absent, Order.class).getComment());
        // wrapper absent vs empty wrapper: minOccurs 1 applies to a present wrapper; absent wrapper is null
        Order noLines = read("<order xmlns='urn:orders' id='o'><customer id='c'><name>N</name></customer></order>", Order.class);
        assertNull(noLines.lines);
        assertEquals(XmlErrorCode.BIND_CARDINALITY, code(() -> read("<order xmlns='urn:orders' id='o'><customer id='c'><name>N</name>"
                + "</customer><lines/></order>", Order.class)));
    }

    @Test
    void requiredDuplicateOrderAndCardinality() {
        assertEquals(XmlErrorCode.BIND_REQUIRED, code(() -> read("<order xmlns='urn:orders'><customer id='c'><name>N</name></customer></order>",
                Order.class)), "required attribute");
        assertEquals(XmlErrorCode.BIND_REQUIRED, code(() -> read("<order xmlns='urn:orders' id='o'/>", Order.class)), "required element");
        assertEquals(XmlErrorCode.BIND_REQUIRED, code(() -> read("<order xmlns='urn:orders' id='o'><customer id='c'/></order>", Order.class)),
                "required element of a nested record");
        assertEquals(XmlErrorCode.BIND_DUPLICATE, code(() -> read(ORDER_OK.replace("</order>", "<shipped>2026-11-28</shipped></order>"),
                Order.class)));
        assertEquals(XmlErrorCode.BIND_ORDER, code(() -> read(ORDER_OK.replace("<shipped>2026-11-28</shipped>", "")
                .replace("<lines>", "<shipped>2026-11-28</shipped><lines>"), Order.class)));
        assertEquals(XmlErrorCode.BIND_ORDER, code(() -> read(ORDER_OK.replace("</order>", "<tag>a</tag><comment>c</comment><tag>b</tag></order>"),
                Order.class)), "repeated items must be contiguous in a sequence");
        Order tags = read(ORDER_OK.replace("</order>", "<tag>a</tag><tag>b</tag><comment>c</comment></order>"), Order.class);
        assertEquals(List.of("a", "b"), tags.tags);
        StringBuilder many = new StringBuilder("<order xmlns='urn:orders' id='o'><customer id='c'><name>N</name></customer><lines>");
        for (int i = 0; i < 101; i++) {
            many.append("<line sku='a' qty='1'><price>1</price></line>");
        }
        assertEquals(XmlErrorCode.BIND_CARDINALITY, code(() -> read(many + "</lines></order>", Order.class)), "maxOccurs 100");
        assertEquals(XmlErrorCode.BIND_DUPLICATE, code(() -> read(ORDER_OK.replace("<lines>", "<lines></lines><lines>"), Order.class)));
    }

    @Test
    void unknownContentPoliciesNeverBypassWellFormedness() {
        assertEquals(XmlErrorCode.BIND_UNKNOWN_ELEMENT, code(() -> read(ORDER_OK.replace("</order>", "<x/></order>"), Order.class)));
        assertEquals(XmlErrorCode.BIND_UNKNOWN_ATTRIBUTE, code(() -> read(ORDER_OK.replace("id='o1'", "id='o1' z='1'"), Order.class)));
        assertEquals(XmlErrorCode.BIND_UNKNOWN_ATTRIBUTE, code(() -> read(ORDER_OK.replace("<shipped>", "<shipped z='1'>"), Order.class)),
                "attributes on simple-content children follow the parent's policy");
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_TEXT, code(() -> read(ORDER_OK.replace("<shipped>", "text<shipped>"), Order.class)));
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_CHILD, code(() -> read(ORDER_OK.replace("<note>n</note>", "<note>n<b/></note>"), Order.class)));
        assertEquals(XmlErrorCode.BIND_UNSUPPORTED, code(() -> read(ORDER_OK.replace("<customer id='c1'>", "<customer " + XSI
                + " xsi:type='Other' id='c1'>"), Order.class)), "xsi:type is never honored");
        Order hinted = read(ORDER_OK.replace("id='o1'", XSI + " xsi:schemaLocation='urn:orders o.xsd' id='o1'"), Order.class);
        assertEquals("o1", hinted.id, "schemaLocation hints are ignored, never resolved");
        // SKIP: ignored, but still parsed fully
        Lenient l = read("<Lenient a='1' extra='2'><y>Y</y><zz><deep a='1'>t</deep></zz><x>X</x><i>1</i><i>2</i></Lenient>", Lenient.class);
        assertEquals(new Lenient("1", "X", "Y", List.of(1, 2)), l);
        assertEquals(XmlErrorCode.BIND_DUPLICATE, code(() -> read("<Lenient><x>1</x><x>2</x></Lenient>", Lenient.class)),
                "ANY order still rejects duplicates");
        for (String bad : List.of("<Lenient><zz><a></b></zz></Lenient>", "<Lenient><zz>&undefined;</zz></Lenient>",
                "<Lenient><zz><a x='1' x='2'/></zz></Lenient>", "<Lenient><zz>\u0001</zz></Lenient>", "<Lenient><zz><p:a/></zz></Lenient>")) {
            XmlException x = assertThrows(XmlException.class, () -> read(bad, Lenient.class), bad);
            assertTrue(x.category() == XmlErrorCategory.MALFORMED_XML || x.category() == XmlErrorCategory.NAMESPACE_ERROR, bad + " -> " + x.code());
        }
        byte[] overlong = {'<', 'L', 'e', 'n', 'i', 'e', 'n', 't', '>', '<', 'z', 'z', '>', (byte) 0xC0, (byte) 0xAF, '<', '/', 'z', 'z', '>',
            '<', '/', 'L', 'e', 'n', 'i', 'e', 'n', 't', '>'};
        assertEquals(XmlErrorCategory.INVALID_ENCODING, assertThrows(XmlException.class, () -> B.read(overlong, Lenient.class)).category(),
                "skipped content is still decoded and validated");
    }

    @Test
    void wholeDocumentValidationAndTrailingInput() {
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_ELEMENT, code(() -> read("<other/>", Order.class)));
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_ELEMENT, code(() -> read("<order/>", Order.class)), "namespace is part of the root name");
        for (String trailing : List.of("<x/>", "text", "<!-- unclosed", "<", "&amp;")) {
            assertThrows(XmlException.class, () -> read(ORDER_OK + trailing, Order.class), trailing);
        }
        assertEquals("o1", read("<?xml version='1.0'?><!--c--><?pi x?>" + ORDER_OK + "<!--e-->\n<?pi?>", Order.class).id);
        assertThrows(XmlException.class, () -> read(ORDER_OK.substring(0, ORDER_OK.length() - 3), Order.class), "truncated document");
        assertThrows(XmlException.class, () -> read("<!DOCTYPE order>" + ORDER_OK, Order.class), "DTD prohibited");
        assertEquals(Order.class, B.read(XmlSource.bytes(b(ORDER_OK))).getClass(), "root dispatch through the registry");
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_ELEMENT, code(() -> B.read(XmlSource.bytes(b("<nope/>")))));
    }

    @Test
    void textContentDefaultsAndEmptyTypes() {
        assertEquals(new Price("USD", new BigDecimal("9.99")), read("<Price currency='USD'> 9.99 </Price>", Price.class));
        assertEquals(new Price("EUR", new BigDecimal("1")), read("<Price>1</Price>", Price.class), "attribute default");
        assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, code(() -> read("<Price/>", Price.class)));
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_CHILD, code(() -> read("<Price><x/></Price>", Price.class)));
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Price currency=\"USD\">2.50</Price>",
                s(B.writeBytes(new Price("USD", new BigDecimal("2.50")), Price.class)));
        assertEquals(new Defaults(3, new BigDecimal("1.50"), Kind.EXPRESS, "", true), read("<Defaults/>", Defaults.class));
        assertEquals(new Defaults(4, new BigDecimal("2"), Kind.PICKUP, "x", false),
                read("<Defaults n='4'><d>2</d><k>PICKUP</k><s>x</s><b>false</b></Defaults>", Defaults.class));
        assertEquals(new Empty(), read("<Empty> <!-- --> </Empty>", Empty.class));
        assertEquals(XmlErrorCode.BIND_UNKNOWN_ELEMENT, code(() -> read("<Empty><x/></Empty>", Empty.class)));
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Empty/>", s(B.writeBytes(new Empty(), Empty.class)));
    }

    @Test
    void namespacesAreMatchedByExpandedNameAndWrittenDeterministically() {
        Spaces v = new Spaces("b", "a", "p", "u", "q", "o", new Price("CHF", BigDecimal.TEN));
        String out = s(B.writeBytes(v, Spaces.class));
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><root xmlns=\"urn:a\" xmlns:ns1=\"urn:a\" xmlns:ns2=\"urn:b\""
                + " ns2:battr=\"b\" ns1:aattr=\"a\" plain=\"p\"><unqualified xmlns=\"\">u</unqualified><qualified>q</qualified><other xmlns=\"urn:b\">o</other>"
                + "<price xmlns=\"urn:b\" currency=\"CHF\">10</price></root>", out);
        assertEquals(v, B.read(b(out), Spaces.class));
        // any prefixes in the input; unprefixed attributes are in no namespace
        Spaces other = read("<x:root xmlns:x='urn:a' xmlns:y='urn:b' y:battr='b' x:aattr='a' plain='p'><unqualified>u</unqualified>"
                + "<x:qualified>q</x:qualified><y:other>o</y:other><y:price currency='CHF'>10</y:price></x:root>", Spaces.class);
        assertEquals(v, other);
        assertEquals(XmlErrorCode.BIND_UNKNOWN_ATTRIBUTE, code(() -> read("<root xmlns='urn:a' battr='b'/>", Spaces.class)),
                "an unqualified attribute is not the urn:b attribute");
        assertEquals(XmlErrorCode.BIND_UNKNOWN_ELEMENT, code(() -> read("<root xmlns='urn:a'><unqualified xmlns='urn:a'>u</unqualified></root>",
                Spaces.class)));
    }

    @Test
    void writerRejectsUnrepresentableValues() {
        Order o = read(ORDER_OK, Order.class);
        o.customer = null;
        assertEquals(XmlErrorCode.BIND_INVALID_VALUE, code(() -> B.writeBytes(o, Order.class)), "required null");
        Order o2 = read(ORDER_OK, Order.class);
        o2.lines.add(null);
        assertEquals(XmlErrorCode.BIND_INVALID_VALUE, code(() -> B.writeBytes(o2, Order.class)), "null list item");
        Order o3 = read(ORDER_OK, Order.class);
        o3.setComment("bad \u0001 char");
        assertEquals(XmlErrorCode.WRITER_INVALID_CHARACTER, code(() -> B.writeBytes(o3, Order.class)));
        Order o4 = read(ORDER_OK, Order.class);
        o4.setComment("half \uD800");
        assertEquals(XmlErrorCode.WRITER_INVALID_CHARACTER, code(() -> B.writeBytes(o4, Order.class)));
        Order o5 = read(ORDER_OK, Order.class);
        o5.shipped = LocalDate.of(10000, 1, 1);
        assertEquals(XmlErrorCode.BIND_INVALID_VALUE, code(() -> B.writeBytes(o5, Order.class)));
        assertEquals(XmlErrorCode.BIND_INVALID_VALUE, code(() -> B.writeBytes(null, Order.class)));
        // CR in text survives a round trip (written as a character reference)
        Order o6 = read(ORDER_OK, Order.class);
        o6.setComment("a\r\nb\rc ]]> &");
        assertEquals("a\r\nb\rc ]]> &", roundTrip(o6, Order.class).getComment());
    }

    static Node chain(int depth) {
        Node n = new Node("leaf", List.of());
        for (int i = 0; i < depth - 1; i++) {
            n = new Node(String.valueOf(i), List.of(n));
        }
        return n;
    }

    @Test
    void nestingDepthIsBoundedOnReadAndWrite() {
        XmlBinder small = XmlBinder.of(XmlEngine.secure(), REG, BindingOptions.defaults().withMaxDepth(10));
        assertEquals(chain(10), small.read(B.writeBytes(chain(10), Node.class), Node.class));
        byte[] deep = B.writeBytes(chain(11), Node.class);
        assertEquals(XmlErrorCode.BIND_DEPTH_LIMIT, assertThrows(XmlException.class, () -> small.read(deep, Node.class)).code());
        assertEquals(XmlErrorCode.BIND_DEPTH_LIMIT, assertThrows(XmlException.class, () -> small.writeBytes(chain(11), Node.class)).code());
        // a cyclic object graph stops at maxDepth instead of overflowing the stack
        List<Node> kids = new ArrayList<>();
        Node cyc = new Node("c", kids);
        kids.add(cyc);
        assertEquals(XmlErrorCode.BIND_DEPTH_LIMIT, code(() -> B.writeBytes(cyc, Node.class)));
        // default: 256 levels fine; the kernel depth limit stays authoritative
        assertEquals(chain(200), roundTrip(chain(200), Node.class));
        assertThrows(IllegalArgumentException.class, () -> XmlBinder.of(XmlEngine.builder().limits(XmlLimits.builder().maxDepth(8).build()).build(),
                REG, BindingOptions.defaults().withMaxDepth(9)));
    }

    @Test
    void listSizeIsBounded() {
        XmlBinder small = XmlBinder.of(XmlEngine.secure(), REG, BindingOptions.defaults().withMaxListSize(3));
        assertEquals(List.of(1, 2, 3), small.read(b("<Lenient><i>1</i><i>2</i><i>3</i></Lenient>"), Lenient.class).items());
        assertEquals(XmlErrorCode.BIND_LIST_LIMIT, assertThrows(XmlException.class,
                () -> small.read(b("<Lenient><i>1</i><i>2</i><i>3</i><i>4</i></Lenient>"), Lenient.class)).code());
    }

    @Test
    void streamingRecordsAreBoundedAndPublishedOnlyWhenComplete() {
        StringBuilder doc = new StringBuilder("<feed xmlns:o='urn:orders'><meta>skip <b>me</b></meta><batch>");
        for (int i = 0; i < 50; i++) {
            doc.append(ORDER_OK.replace("id='o1'", "id='o" + i + "'"));
        }
        doc.append("</batch></feed>");
        List<String> ids = new ArrayList<>();
        try (RecordStream<Order> s = B.stream(XmlSource.bytes(b(doc.toString())), Order.class,
                List.of(XmlName.local("feed"), XmlName.local("batch")))) {
            s.forEachRemaining(o -> ids.add(o.id));
            assertEquals(50, s.count());
        }
        assertEquals("o49", ids.get(49));
        // record-size limit applies per record, not to the document
        XmlEngine limited = XmlEngine.builder().limits(XmlLimits.builder().maxRecordBytes(ORDER_OK.length() + 20).build()).build();
        XmlBinder lb = XmlBinder.of(limited, REG);
        try (RecordStream<Order> s = lb.stream(XmlSource.bytes(b(doc.toString())), Order.class, List.of(XmlName.local("feed"),
                XmlName.local("batch")))) {
            int n = 0;
            while (s.hasNext()) {
                s.next();
                n++;
            }
            assertEquals(50, n);
        }
        String big = ORDER_OK.replace("<note>n</note>", "<note>" + "n".repeat(200) + "</note>");
        try (RecordStream<Order> s = lb.stream(XmlSource.bytes(b("<feed><batch>" + ORDER_OK + big + "</batch></feed>")), Order.class,
                List.of(XmlName.local("feed"), XmlName.local("batch")))) {
            assertNotNull(s.next());
            assertEquals(XmlErrorCode.RECORD_SIZE_LIMIT, assertThrows(XmlException.class, s::next).code());
            assertTrue(s.failed());
            assertFalse(s.hasNext(), "a failed stream is terminated");
        }
        // malformed content after the last record fails the stream before it reports exhaustion
        RecordStream<Order> t = B.stream(XmlSource.bytes(b("<feed><batch>" + ORDER_OK + "</batch><x></feed>")), Order.class,
                List.of(XmlName.local("feed"), XmlName.local("batch")));
        assertNotNull(t.next());
        assertThrows(XmlException.class, t::hasNext);
        // wildcard ancestor
        try (RecordStream<Order> s = B.stream(XmlSource.bytes(b("<a><x>" + ORDER_OK + "</x><y>" + ORDER_OK + "</y></a>")), Order.class,
                List.of(XmlName.local("a"), XmlName.local("")))) {
            assertEquals(2, s.stream().count());
        }
    }

    @Test
    void workingMemoryBudgetCoversBindingScratch() {
        XmlEngine tight = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(65_536).build()).build();
        XmlBinder tb = XmlBinder.of(tight, REG);
        assertEquals("o1", tb.read(b(ORDER_OK), Order.class).id);
        String huge = ORDER_OK.replace("<note>n</note>", "<note>" + "x".repeat(40_000) + "<![CDATA[" + "y".repeat(40_000) + "]]></note>");
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, assertThrows(XmlException.class, () -> tb.read(b(huge), Order.class)).code(),
                "text accumulated across CDATA sections is reserved before allocation");
        XmlEngine shortText = XmlEngine.builder().limits(XmlLimits.builder().maxTextLength(1000).build()).build();
        String split = ORDER_OK.replace("<note>n</note>", "<note>" + "x".repeat(900) + "<![CDATA[" + "y".repeat(900) + "]]></note>");
        assertEquals(XmlErrorCode.TEXT_LENGTH_LIMIT, assertThrows(XmlException.class, () -> XmlBinder.of(shortText, REG).read(b(split),
                Order.class)).code(), "the logical value is limited, not only each text run");
    }

    @Test
    void returnedObjectsOwnTheirDataAndEncodingsAgree() {
        Order a = read(ORDER_OK, Order.class);
        Order b = read(ORDER_OK.replace("Ann", "Bob"), Order.class);
        assertEquals("Ann", a.customer.name(), "no shared buffers between results");
        assertEquals("Bob", b.customer.name());
        byte[] utf16 = ("<?xml version='1.0' encoding='UTF-16'?>" + ORDER_OK).getBytes(StandardCharsets.UTF_16);
        assertEquals(s(B.writeBytes(a, Order.class)), s(B.writeBytes(B.read(utf16, Order.class), Order.class)));
        java.io.ByteArrayOutputStream o16 = new java.io.ByteArrayOutputStream();
        B.write(a, Order.class, o16, io.github.xmlith.XmlWriterOptions.defaults().withEncoding("UTF-16"));
        assertEquals(a.customer, B.read(o16.toByteArray(), Order.class).customer);
    }

    @Test
    void codecsAreThreadSafe() throws Exception {
        List<Thread> ts = new ArrayList<>();
        List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
        String expected = s(B.writeBytes(read(ORDER_OK, Order.class), Order.class));
        for (int t = 0; t < 8; t++) {
            Thread th = new Thread(() -> {
                try {
                    for (int i = 0; i < 500; i++) {
                        assertEquals(expected, s(B.writeBytes(read(ORDER_OK, Order.class), Order.class)));
                    }
                } catch (Throwable x) {
                    errors.add(x);
                }
            });
            ts.add(th);
            th.start();
        }
        for (Thread th : ts) {
            th.join();
        }
        assertEquals(List.of(), errors);
    }
}
