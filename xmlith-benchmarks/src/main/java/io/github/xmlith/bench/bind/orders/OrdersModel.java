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
package io.github.xmlith.bench.bind.orders;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.SplittableRandom;

/** ORD model constants, the deterministic dataset generator (P2-v1) and the semantic digest used for equivalence. */
public final class OrdersModel {
    public static final String NS = "urn:example:orders";
    public static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";

    private OrdersModel() {
    }

    static final String[] WORDS = {"alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel", "india", "juliet",
        "kilo", "lima", "mike", "november", "oscar", "papa", "quebec", "romeo", "sierra", "tango"};
    static final String[] CITIES = {"Hillview", "Lakeside", "Springfield", "Riverton", "Fairview", "Kingsport"};
    static final String[] COUNTRIES = {"DE", "FR", "US", "GB", "NL", "ES", "IT"};

    static String words(SplittableRandom r, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append(i == 0 ? "" : " ").append(WORDS[r.nextInt(WORDS.length)]);
        }
        return b.toString();
    }

    static String money(SplittableRandom r, int max) {
        return BigDecimal.valueOf(r.nextInt(max * 100), 2).toPlainString();
    }

    /**
     * Generates the ORD document of at least {@code targetBytes} bytes from {@code seed} (UTF-8, two-space indentation,
     * default namespace, xsi declared on the root). Deterministic: the SHA-256 of each frozen dataset is checked by
     * {@link io.github.xmlith.bench.P2Fixtures}.
     */
    public static byte[] generate(long seed, long targetBytes) {
        SplittableRandom r = new SplittableRandom(seed);
        StringBuilder b = new StringBuilder((int) Math.min(Integer.MAX_VALUE - 16, targetBytes + 4096));
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Orders xmlns=\"").append(NS).append("\" xmlns:xsi=\"").append(XSI)
                .append("\" batch=\"ORD-").append(seed).append("\">\n");
        String[] statuses = {"open", "shipped", "cancelled", "returned"};
        String[] tiers = {"gold", "silver", "bronze"};
        String[] channels = {"WEB", "STORE", "PHONE", "PARTNER"};
        for (int n = 1; b.length() < targetBytes - 20; n++) {
            b.append("  <Order id=\"O-").append(n).append("\" status=\"").append(statuses[r.nextInt(4)]).append("\" priority=\"")
                    .append(1 + r.nextInt(5)).append("\">\n");
            if (r.nextInt(10) != 0) {
                b.append("    <Placed>2026-").append(String.format("%02d-%02d", 1 + r.nextInt(12), 1 + r.nextInt(28))).append("</Placed>\n");
            }
            b.append("    <Customer tier=\"").append(tiers[r.nextInt(3)]).append("\">\n      <Name>").append(words(r, 2)).append("</Name>\n");
            if (r.nextInt(4) != 0) {
                b.append("      <Email>").append(WORDS[r.nextInt(WORDS.length)]).append('.').append(r.nextInt(1000)).append("@example.com</Email>\n");
            }
            if (r.nextInt(5) != 0) {
                b.append("      <Address><Street>").append(1 + r.nextInt(999)).append(' ').append(words(r, 1)).append(" Street</Street><City>")
                        .append(CITIES[r.nextInt(CITIES.length)]).append("</City><Postcode>").append(10000 + r.nextInt(89999))
                        .append("</Postcode><Country>").append(COUNTRIES[r.nextInt(COUNTRIES.length)]).append("</Country></Address>\n");
            }
            b.append("    </Customer>\n    <Lines>\n");
            int lines = 1 + r.nextInt(6);
            for (int l = 0; l < lines; l++) {
                b.append("      <Line sku=\"SKU-").append(r.nextInt(100000)).append("\" qty=\"").append(1 + r.nextInt(20)).append("\">");
                b.append("<Description>").append(words(r, 1 + r.nextInt(4))).append(r.nextInt(20) == 0 ? " &amp; more" : "").append("</Description>");
                b.append("<UnitPrice>").append(money(r, 500)).append("</UnitPrice>");
                int d = r.nextInt(3);
                if (d == 0) {
                    b.append("<Discount xsi:nil=\"true\"/>");
                } else if (d == 1) {
                    b.append("<Discount>").append(money(r, 20)).append("</Discount>");
                }
                b.append("<TaxRate>0.").append(r.nextInt(3) == 0 ? "07" : "19").append("</TaxRate></Line>\n");
            }
            b.append("    </Lines>\n");
            if (r.nextInt(6) != 0) {
                b.append("    <Channel>").append(channels[r.nextInt(4)]).append("</Channel>\n");
            }
            if (r.nextInt(3) == 0) {
                b.append("    <Notes>");
                for (int k = 0, m = 1 + r.nextInt(3); k < m; k++) {
                    b.append("<Note>").append(words(r, 1 + r.nextInt(6))).append("</Note>");
                }
                b.append("</Notes>\n");
            }
            b.append("    <Total>").append(money(r, 5000)).append("</Total>\n    <Gift>").append(r.nextInt(7) == 0).append("</Gift>\n  </Order>\n");
        }
        b.append("</Orders>\n");
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** SHA-256 over a canonical rendering of every field (null distinct from empty; list order kept). */
    public static String digest(Orders o) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder(512);
            sb.append("batch=").append(q(o.batch)).append(";n=").append(o.order.size()).append('\n');
            md.update(sb.toString().getBytes(StandardCharsets.UTF_8));
            for (Order x : o.order) {
                sb.setLength(0);
                render(x, sb);
                md.update(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void render(Order x, StringBuilder sb) {
        sb.append(q(x.id)).append('|').append(x.status).append('|').append(x.priority).append('|').append(q(x.placed)).append('|');
        Customer c = x.customer;
        if (c == null) {
            sb.append('~');
        } else {
            sb.append('{').append(c.tier).append(',').append(q(c.name)).append(',').append(q(c.email)).append(',');
            Address a = c.address;
            sb.append(a == null ? "~" : "{" + q(a.street) + "," + q(a.city) + "," + q(a.postcode) + "," + q(a.country) + "}").append('}');
        }
        sb.append('|');
        if (x.lines == null) {
            sb.append('~');
        } else {
            for (Line l : x.lines) {
                sb.append('[').append(q(l.sku)).append(',').append(l.qty).append(',').append(q(l.description)).append(',').append(d(l.unitPrice))
                        .append(',').append(d(l.discount)).append(',').append(d(l.taxRate)).append(']');
            }
        }
        sb.append('|').append(x.channel).append('|').append(list(x.notes)).append('|').append(d(x.total)).append('|').append(x.gift).append('\n');
    }

    static String d(BigDecimal b) {
        return b == null ? "~" : b.toPlainString();
    }

    static String list(List<String> l) {
        return l == null ? "~" : String.join(",", l.stream().map(OrdersModel::q).toList());
    }

    static String q(String s) {
        return s == null ? "~" : '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}
