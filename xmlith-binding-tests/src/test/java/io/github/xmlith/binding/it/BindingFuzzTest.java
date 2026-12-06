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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.Nillable;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.binding.it.model.Address;
import io.github.xmlith.binding.it.model.Customer;
import io.github.xmlith.binding.it.model.Kind;
import io.github.xmlith.binding.it.model.Lenient;
import io.github.xmlith.binding.it.model.Line;
import io.github.xmlith.binding.it.model.Order;
import io.github.xmlith.core.XmlEngine;

/**
 * Property and mutation tests of the binding surface (Acceptance: fuzzing of new surfaces). Deterministic seeds;
 * the timed campaign is {@code -Dxmlith.fuzz.seconds=N} (default: a fixed iteration count).
 */
class BindingFuzzTest {
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final XmlBinder B = XmlBinder.of(ENGINE, CodecRegistry.load(BindingFuzzTest.class.getClassLoader()));

    static String str(Random r, boolean controls) {
        String alphabet = controls ? "ab <>&\"'\t\r\n]]>é😀" : "ab <>&\"'é😀";
        StringBuilder b = new StringBuilder();
        for (int i = 0, n = r.nextInt(6); i < n; i++) {
            b.appendCodePoint(alphabet.codePointAt(alphabet.offsetByCodePoints(0, r.nextInt(alphabet.codePointCount(0, alphabet.length())))));
        }
        return b.toString();
    }

    static Order order(Random r) {
        Order o = new Order();
        o.id = str(r, true);
        o.kind = r.nextBoolean() ? null : Kind.values()[r.nextInt(3)];
        o.customer = new Customer(str(r, true), str(r, true), r.nextBoolean() ? null
                : new Address(str(r, true), str(r, false), r.nextBoolean() ? null : str(r, true)), r.nextBoolean() ? null : str(r, false));
        if (r.nextInt(4) != 0) {
            o.lines = new ArrayList<>();
            for (int i = 0, n = 1 + r.nextInt(4); i < n; i++) {
                o.lines.add(new Line(str(r, false), r.nextInt(), new BigDecimal(java.math.BigInteger.valueOf(r.nextLong()), r.nextInt(30) - 10),
                        r.nextBoolean() ? null : str(r, true)));
            }
        }
        o.discount = switch (r.nextInt(3)) {
            case 0 -> null;
            case 1 -> Nillable.nil();
            default -> Nillable.of(BigDecimal.valueOf(r.nextInt(1000), 2));
        };
        o.shipped = r.nextBoolean() ? null : LocalDate.ofEpochDay(r.nextInt(2_000_000) - 700_000);
        o.tags = new ArrayList<>();
        for (int i = 0, n = r.nextInt(3); i < n; i++) {
            o.tags.add(str(r, true));
        }
        o.setComment(r.nextBoolean() ? null : str(r, true));
        return o;
    }

    static String render(Order o) {
        return o.id + "|" + o.kind + "|" + o.customer + "|" + o.lines + "|" + o.discount + "|" + o.shipped + "|" + o.tags + "|" + o.getComment();
    }

    /** Property: write then read is the identity on the object graph, and write is deterministic. */
    @Test
    void writeReadIsIdentityOnRandomGraphs() {
        Random r = new Random(3101);
        for (int i = 0; i < 3000; i++) {
            Order o = order(r);
            if (o.lines != null && o.lines.stream().anyMatch(l -> l.price().scale() < 0)) {
                // a negative scale is written in plain form; BigDecimal equality then compares a different scale
                o.lines.replaceAll(l -> l.price().scale() >= 0 ? l : new Line(l.sku(), l.quantity(), l.price().setScale(0), l.note()));
            }
            byte[] x = B.writeBytes(o, Order.class);
            Order back = B.read(x, Order.class);
            assertEquals(render(o), render(back), () -> new String(x, StandardCharsets.UTF_8));
            assertTrue(java.util.Arrays.equals(x, B.writeBytes(back, Order.class)));
        }
    }

    static boolean wellFormed(byte[] doc) {
        try (XmlCursor c = ENGINE.open(XmlSource.bytes(doc))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                // drain
            }
            return true;
        } catch (XmlException e) {
            return false;
        }
    }

    static byte[] mutate(byte[] d, Random r) {
        byte[] m = d.clone();
        int edits = 1 + r.nextInt(3);
        for (int e = 0; e < edits; e++) {
            int p = r.nextInt(m.length);
            switch (r.nextInt(5)) {
                case 0 -> m[p] = (byte) r.nextInt(256);
                case 1 -> m[p] = (byte) "<>&/'\"=:x ;#]!?-".charAt(r.nextInt(16));
                case 2 -> {
                    byte[] n = new byte[m.length - 1];
                    System.arraycopy(m, 0, n, 0, p);
                    System.arraycopy(m, p + 1, n, p, m.length - p - 1);
                    m = n.length == 0 ? m : n;
                }
                case 3 -> {
                    int q = r.nextInt(m.length);
                    byte t = m[p];
                    m[p] = m[q];
                    m[q] = t;
                }
                default -> {
                    byte[] ins = "<zz a='1'>t</zz>".getBytes(StandardCharsets.UTF_8);
                    byte[] n = new byte[m.length + ins.length];
                    System.arraycopy(m, 0, n, 0, p);
                    System.arraycopy(ins, 0, n, p, ins.length);
                    System.arraycopy(m, p, n, p + ins.length, m.length - p);
                    m = n;
                }
            }
        }
        return m;
    }

    /**
     * Mutation fuzzing: binding throws only XmlException; it never accepts a document the kernel rejects (unknown-content
     * SKIP policies and simple-content shortcuts cannot bypass well-formedness); whatever it accepts writes and re-reads to
     * the same graph.
     */
    @Test
    void mutatedDocumentsFailCleanlyAndNeverBypassTheKernel() {
        long seconds = Long.getLong("xmlith.fuzz.seconds", 0);
        long deadline = System.nanoTime() + seconds * 1_000_000_000L;
        Random r = new Random(Long.getLong("xmlith.fuzz.seed", 3102));
        List<byte[]> seeds = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            seeds.add(B.writeBytes(order(r), Order.class));
        }
        seeds.add("<Lenient a='1' z='2'><zz><q>1</q></zz><y>Y</y><x>X</x><i>1</i></Lenient>".getBytes(StandardCharsets.UTF_8));
        long iterations = 0;
        int accepted = 0;
        int rejected = 0;
        for (long i = 0; seconds > 0 ? System.nanoTime() < deadline : i < 20_000; i++) {
            byte[] seed = seeds.get(r.nextInt(seeds.size()));
            byte[] doc = mutate(seed, r);
            boolean lenient = seed == seeds.get(seeds.size() - 1);
            Object v;
            try {
                v = lenient ? B.read(doc, Lenient.class) : B.read(doc, Order.class);
            } catch (XmlException expected) {
                rejected++;
                iterations++;
                continue;
            } catch (RuntimeException | Error other) {
                throw new AssertionError("non-XmlException for seed index, iteration " + i + ": " + new String(doc, StandardCharsets.ISO_8859_1),
                        other);
            }
            accepted++;
            iterations++;
            assertTrue(wellFormed(doc), () -> "binding accepted a document the kernel rejects: " + new String(doc, StandardCharsets.ISO_8859_1));
            if (v instanceof Order o) {
                assertEquals(render(o), render(B.read(B.writeBytes(o, Order.class), Order.class)));
            }
        }
        assertTrue(accepted > 0 && rejected > 0, "accepted " + accepted + ", rejected " + rejected);
        System.out.println("binding fuzz: iterations=" + iterations + " accepted=" + accepted + " rejected=" + rejected);
    }
}
