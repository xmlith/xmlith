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
package io.github.xmlith.binding.processor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;

class EndToEndTest {
    static final String ITEM = """
            package m;
            import io.github.xmlith.binding.annotation.*;
            import java.util.List;
            @XmlBound(namespace = "urn:t")
            @XmlRoot(name = "Item")
            public record Item(@XmlAttr String id, @XmlChild(name = "N", required = true) long n,
                               @XmlChild(name = "Tag") List<String> tags, Color color) {
            }
            """;
    static final String COLOR = """
            package m;
            import io.github.xmlith.binding.annotation.XmlEnumName;
            public enum Color { @XmlEnumName("red") RED, GREEN }
            """;
    static final String BOX = """
            package m;
            import io.github.xmlith.binding.annotation.*;
            import java.util.List;
            @XmlBound(namespace = "urn:t")
            @XmlRoot
            public class Box {
                @XmlChild(name = "Item") public List<Item> items;
                @XmlAttr(defaultValue = "7") public int size;
                private String label;
                @XmlChild public String getLabel() { return label; }
                public void setLabel(String l) { label = l; }
            }
            """;

    @Test
    void nativeRecordAndPojoRoundTrip(@TempDir Path dir) throws Exception {
        Compile.Result r = Compile.run(dir, Map.of("m/Item.java", ITEM, "m/Color.java", COLOR, "m/Box.java", BOX));
        assertTrue(r.success(), r.errors().toString());
        assertEquals(java.util.List.of(), r.warnings(), "generated code compiles without warnings under -Xlint:all");
        ClassLoader cl = r.loader();
        CodecRegistry reg = CodecRegistry.load(cl);
        assertEquals(2, reg.codecs().size());
        XmlBinder b = XmlBinder.of(XmlEngine.secure(), reg);
        Class<?> box = cl.loadClass("m.Box");
        String xml = "<Box xmlns='urn:t'><Item id='a'><N>1</N><Tag>x</Tag><Tag>y</Tag><color>red</color></Item>"
                + "<Item><N>2</N></Item><label>L</label></Box>";
        Object v = b.read(xml.getBytes(StandardCharsets.UTF_8), box);
        @SuppressWarnings("unchecked")
        byte[] out = b.writeBytes(v, (Class<Object>) box);
        String s = new String(out, StandardCharsets.UTF_8);
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Box xmlns=\"urn:t\" size=\"7\"><Item id=\"a\"><N>1</N><Tag>x</Tag>"
                + "<Tag>y</Tag><color>red</color></Item><Item><N>2</N></Item><label>L</label></Box>", s);
        @SuppressWarnings("unchecked")
        byte[] again = b.writeBytes(b.read(out, box), (Class<Object>) box);
        assertEquals(s, new String(again, StandardCharsets.UTF_8));
    }
}
