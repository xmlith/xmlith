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
package io.github.xmlith.binding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.spi.BindingReader;
import io.github.xmlith.binding.spi.BindingWriter;
import io.github.xmlith.binding.spi.NameTable;
import io.github.xmlith.core.XmlEngine;

/** Hand-written codec over the SPI: the shape generated codecs take (runtime smoke test). */
class RuntimeSmokeTest {
    record Item(String id, long n, List<String> tags) {
    }

    static final class ItemCodec implements XmlCodec<Item> {
        static final String NS = "urn:t";
        static final NameTable ATTRS = NameTable.of("", "id");
        static final NameTable ELEMS = NameTable.of(NS, "N", NS, "Tag");

        public Class<Item> type() {
            return Item.class;
        }

        public XmlName elementName() {
            return new XmlName(NS, "Item", "");
        }

        public Item read(BindingReader in) {
            in.enter();
            BindingReader.Names a = in.resolve(ATTRS);
            String id = null;
            for (int i = 0, n = in.attributeCount(); i < n; i++) {
                if (in.attribute(a, i) == 0) {
                    id = in.attributeString(i);
                } else {
                    in.otherAttribute(i, false);
                }
            }
            BindingReader.Names e = in.resolve(ELEMS);
            long n = 0;
            boolean hasN = false;
            List<String> tags = new ArrayList<>();
            int pos = 0;
            while (in.nextChild()) {
                int k = in.element(e, pos);
                if (k < pos && k >= 0) {
                    throw in.order("element");
                }
                switch (k) {
                    case 0 -> {
                        if (hasN) {
                            throw in.duplicate("N");
                        }
                        hasN = true;
                        in.simpleAttributes(false);
                        n = in.readLong();
                    }
                    case 1 -> {
                        in.listItem(tags.size(), -1, "Tag");
                        in.simpleAttributes(false);
                        tags.add(in.readString());
                    }
                    default -> in.unknownElement(false);
                }
                pos = Math.max(pos, k);
            }
            if (!hasN) {
                throw in.required("N", "Item");
            }
            in.exit();
            return new Item(id, n, List.copyOf(tags));
        }

        public void write(Item v, BindingWriter out, String uri, String local) {
            out.start(uri, local);
            if (v.id() != null) {
                out.attribute("", "id", v.id());
            }
            out.element(NS, "N", v.n());
            for (String t : v.tags()) {
                out.element(NS, "Tag", t);
            }
            out.end();
        }

        public String mappingDescription() {
            return "Item";
        }
    }

    static final XmlBinder B = XmlBinder.of(XmlEngine.secure(), CodecRegistry.of(new ItemCodec()));

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void roundTrip() {
        Item it = B.read(b("<?xml version='1.0'?><Item xmlns='urn:t' id='a'>\n <N> 42 </N><!--c--><Tag>x</Tag><Tag></Tag></Item>\n"), Item.class);
        assertEquals(new Item("a", 42, List.of("x", "")), it);
        byte[] out = B.writeBytes(it, Item.class);
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Item xmlns=\"urn:t\" id=\"a\"><N>42</N><Tag>x</Tag><Tag/></Item>",
                new String(out, StandardCharsets.UTF_8));
        assertEquals(it, B.read(out, Item.class));
        assertEquals(Long.MIN_VALUE, B.read(B.writeBytes(new Item(null, Long.MIN_VALUE, List.of()), Item.class), Item.class).n());
    }

    @Test
    void errors() {
        XmlException e = assertThrows(XmlException.class, () -> B.read(b("<Item xmlns='urn:t'><N>1</N><N>2</N></Item>"), Item.class));
        assertEquals(XmlErrorCode.BIND_DUPLICATE, e.code());
        assertEquals(XmlErrorCode.BIND_ORDER, assertThrows(XmlException.class,
                () -> B.read(b("<Item xmlns='urn:t'><Tag/><N>1</N></Item>"), Item.class)).code());
        assertEquals(XmlErrorCode.BIND_REQUIRED, assertThrows(XmlException.class, () -> B.read(b("<Item xmlns='urn:t'/>"), Item.class)).code());
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_TEXT, assertThrows(XmlException.class,
                () -> B.read(b("<Item xmlns='urn:t'>x<N>1</N></Item>"), Item.class)).code());
        assertEquals(XmlErrorCode.BIND_UNKNOWN_ATTRIBUTE, assertThrows(XmlException.class,
                () -> B.read(b("<Item xmlns='urn:t' z='1'><N>1</N></Item>"), Item.class)).code());
        assertEquals(XmlErrorCode.BIND_NIL, assertThrows(XmlException.class,
                () -> B.read(b("<Item xmlns='urn:t' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><N xsi:nil='true'/></Item>"),
                        Item.class)).code());
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_CHILD, assertThrows(XmlException.class,
                () -> B.read(b("<Item xmlns='urn:t'><N>1<x/></N></Item>"), Item.class)).code());
        assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, assertThrows(XmlException.class,
                () -> B.read(b("<Item xmlns='urn:t'><N>1.0</N></Item>"), Item.class)).code());
        // malformed trailing input after a complete record fails the whole read
        assertEquals(io.github.xmlith.XmlErrorCategory.MALFORMED_XML, assertThrows(XmlException.class,
                () -> B.read(b("<Item xmlns='urn:t'><N>1</N></Item><x/>"), Item.class)).category());
        assertEquals(XmlErrorCode.BIND_UNEXPECTED_ELEMENT, assertThrows(XmlException.class, () -> B.read(b("<Item><N>1</N></Item>"), Item.class)).code());
    }

    @Test
    void streaming() {
        String doc = "<r><skip><Item xmlns='urn:t'><N>9</N></Item></skip><g><Item xmlns='urn:t'><N>1</N></Item>"
                + "<Item xmlns='urn:t'><N>2</N></Item></g></r>";
        List<Long> got = new ArrayList<>();
        try (RecordStream<Item> s = B.stream(XmlSource.bytes(b(doc)), Item.class, List.of(XmlName.local("r"), XmlName.local("g")))) {
            s.forEachRemaining(i -> got.add(i.n()));
        }
        assertEquals(List.of(1L, 2L), got);
        RecordStream<Item> s = B.stream(XmlSource.bytes(b("<r><Item xmlns='urn:t'><N>1</N></Item><Item xmlns='urn:t'><N>x</N></Item></r>")),
                Item.class, List.of(XmlName.local("r")));
        assertEquals(1, s.next().n());
        assertThrows(XmlException.class, s::next);
        assertEquals(true, s.failed());
    }
}
