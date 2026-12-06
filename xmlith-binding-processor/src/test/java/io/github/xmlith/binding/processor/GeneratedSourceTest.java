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
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.binding.XmlCodec;
import io.github.xmlith.core.XmlEngine;

/** Generated-source snapshots, reproducibility, classloader isolation and unload. */
class GeneratedSourceTest {
    static Map<String, String> model() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("m/Item.java", EndToEndTest.ITEM);
        m.put("m/Color.java", EndToEndTest.COLOR);
        m.put("m/Box.java", EndToEndTest.BOX);
        return m;
    }

    static final List<String> FILES = List.of("m/BoxXmlCodec.java", "m/ItemXmlCodec.java", "m/XmlEngineCodecs.java");

    /**
     * Snapshot of the generated sources (src/test/resources/snapshots). To refresh after an intended generator change:
     * run with -Dxmlith.updateSnapshots=true and review the diff.
     */
    @Test
    void generatedSourcesMatchTheSnapshots(@TempDir Path dir) throws Exception {
        Compile.Result r = Compile.run(dir, model());
        assertTrue(r.success(), r.errors().toString());
        assertEquals(FILES, r.generatedFiles());
        Path snaps = Path.of("src/test/resources/snapshots");
        for (String f : FILES) {
            String actual = r.source(f);
            Path snap = snaps.resolve(f.replace('/', '_') + ".txt");
            if (Boolean.getBoolean("xmlith.updateSnapshots")) {
                Files.writeString(snap, actual);
            }
            assertEquals(Files.readString(snap), actual, f + " differs from its snapshot");
            assertTrue(!actual.matches("(?s).*20[0-9]{2}-[0-9]{2}-[0-9]{2}.*"), "no timestamps in " + f);
        }
        Path services = r.classes().resolve("META-INF/services/io.github.xmlith.binding.XmlCodecProvider");
        assertEquals("m.XmlEngineCodecs\n", Files.readString(services));
    }

    @Test
    void generationIsReproducibleAcrossRunsAndInputOrder(@TempDir Path dir) throws Exception {
        Compile.Result a = Compile.run(dir.resolve("a"), model());
        Map<String, String> reversed = new LinkedHashMap<>();
        List<String> keys = List.copyOf(model().keySet());
        for (int i = keys.size() - 1; i >= 0; i--) {
            reversed.put(keys.get(i), model().get(keys.get(i)));
        }
        Compile.Result b = Compile.run(dir.resolve("b"), reversed);
        for (String f : FILES) {
            assertEquals(a.source(f), b.source(f), f);
        }
        for (String c : List.of("m/BoxXmlCodec.class", "m/ItemXmlCodec.class")) {
            assertTrue(java.util.Arrays.equals(Files.readAllBytes(a.classes().resolve(c)), Files.readAllBytes(b.classes().resolve(c))),
                    c + " byte-identical");
        }
    }

    @Test
    void escapingProducesValidSourceForHostileStrings(@TempDir Path dir) throws Exception {
        String hostile = "a\\\"b\\u0041\\\\c */ \\n\\r\\t \\u00e9\\uD83D\\uDE00 \\\\u000a";
        String src = "package h;\nimport io.github.xmlith.binding.annotation.*;\n@XmlBound(namespace = \"urn:x?" + hostile + "\")\n@XmlRoot\n"
                + "public record H(@XmlChild(defaultValue = \"" + hostile + "\") String s, @XmlAttr(defaultValue = \"*/\") String a) {}\n";
        Compile.Result r = Compile.run(dir, Map.of("h/H.java", src));
        assertTrue(r.success(), r.errors().toString());
        ClassLoader cl = r.loader();
        Class<?> h = cl.loadClass("h.H");
        @SuppressWarnings("unchecked")
        XmlCodec<Object> c = (XmlCodec<Object>) CodecRegistry.load(cl).codec(h);
        Object v = XmlBinder.of(XmlEngine.secure(), CodecRegistry.of(c)).read(("<H xmlns='urn:x?a&quot;bA\\c */ &#10;&#13;&#9; "
                + "\u00e9\uD83D\uDE00 \\u000a'/>").getBytes(StandardCharsets.UTF_8), (Class<Object>) h);
        assertEquals("a\"bA\\c */ \n\r\t \u00e9\uD83D\uDE00 \\u000a", h.getMethod("s").invoke(v), "default value preserved exactly");
        assertEquals("*/", h.getMethod("a").invoke(v));
    }

    @Test
    void codecsAreIsolatedPerClassLoaderAndUnloadable(@TempDir Path dir) throws Exception {
        Compile.Result r = Compile.run(dir, model());
        assertTrue(r.success());
        URLClassLoader l2 = (URLClassLoader) r.loader();
        CodecRegistry r2 = CodecRegistry.load(l2);
        WeakReference<ClassLoader> ref = useAndDrop(r, r2);
        assertEquals(0, CodecRegistry.load(ClassLoader.getPlatformClassLoader()).codecs().size(),
                "no global registry: an unrelated loader sees no codecs");
        for (int i = 0; i < 50 && ref.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(ref.get(), "the model classloader is collectable: nothing in xmlith-binding retains it");
        assertEquals(2, r2.codecs().size());
    }

    /** Loads the model in a fresh loader, binds once, checks isolation against {@code other}; returns a weak reference. */
    private static WeakReference<ClassLoader> useAndDrop(Compile.Result r, CodecRegistry other) throws Exception {
        URLClassLoader l1 = (URLClassLoader) r.loader();
        CodecRegistry r1 = CodecRegistry.load(l1);
        Class<?> box1 = l1.loadClass("m.Box");
        Class<?> box2 = other.codecs().get(0).type().getClassLoader().loadClass("m.Box");
        assertNotSame(box1, box2);
        assertNotSame(r1.codec(box1), other.codec(box2));
        assertThrowsIae(() -> r1.codec(box2));
        byte[] xml = "<Box xmlns='urn:t'><label>x</label></Box>".getBytes(StandardCharsets.UTF_8);
        XmlBinder.of(XmlEngine.secure(), r1).read(xml, box1);
        l1.close();
        return new WeakReference<>(l1);
    }

    static void assertThrowsIae(Runnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("expected IllegalArgumentException");
    }
}
