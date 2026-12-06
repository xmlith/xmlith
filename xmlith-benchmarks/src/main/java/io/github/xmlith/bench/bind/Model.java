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
package io.github.xmlith.bench.bind;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/** Model constants and the semantic model digest used to verify binding equivalence. */
public final class Model {
    public static final String NS = "urn:example:tx";

    private Model() {
    }

    /** SHA-256 over a canonical rendering of every field (null distinct from empty). */
    public static String digest(Transactions t) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder(512);
            sb.append("batch=").append(q(t.batch)).append(";n=").append(t.transaction.size()).append('\n');
            md.update(sb.toString().getBytes(StandardCharsets.UTF_8));
            for (Transaction x : t.transaction) {
                sb.setLength(0);
                render(x, sb);
                md.update(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static void render(Transaction x, StringBuilder sb) {
        sb.append(q(x.idAttr)).append('|').append(q(x.currency)).append('|').append(q(x.status)).append('|')
                .append(x.id).append('|').append(q(x.account)).append('|').append(q(x.timestamp)).append('|')
                .append(x.amount == null ? "~" : x.amount.toPlainString()).append('|')
                .append(x.fee == null ? "~" : x.fee.toPlainString()).append('|')
                .append(x.rate == null ? "~" : x.rate.toPlainString()).append('|')
                .append(q(x.description)).append('|');
        if (x.merchant == null) {
            sb.append("~|");
        } else {
            sb.append('{').append(q(x.merchant.name)).append(',').append(q(x.merchant.category)).append(',')
                    .append(q(x.merchant.city)).append(',').append(q(x.merchant.country)).append("}|");
        }
        sb.append(q(x.channel)).append('|').append(q(x.cardType)).append('|').append(q(x.authCode)).append('|')
                .append(q(x.reference)).append('|').append(x.batchId).append('|').append(x.installments).append('|')
                .append(x.recurring).append('|').append(x.score == null ? "~" : x.score.toPlainString()).append('|')
                .append(q(x.memo)).append('|').append(tags(x.tags)).append('|').append(q(x.postalCode)).append('|')
                .append(q(x.region)).append('\n');
    }

    private static String tags(List<String> l) {
        return l == null ? "~" : String.join(",", l.stream().map(Model::q).toList());
    }

    private static String q(String s) {
        return s == null ? "~" : '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}
