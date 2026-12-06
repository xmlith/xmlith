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
package io.github.xmlith.conformance;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.testkit.Corpus;

/** Writes the pre-execution classification of every W3C case to docs/conformance/w3c-classification.csv. */
public final class ClassifyTool {
    private ClassifyTool() {
    }

    public static void main(String[] args) throws Exception {
        Path repo = Corpus.repoRoot();
        List<W3cSuite.Case> cases = W3cSuite.load(W3cSuite.root(repo));
        StringBuilder sb = new StringBuilder("id,type,category,reason,recommendation,version,edition,namespace,entities,uri\n");
        Map<W3cSuite.Category, Integer> counts = new EnumMap<>(W3cSuite.Category.class);
        int missing = 0;
        for (W3cSuite.Case c : cases) {
            if (!Files.exists(c.file())) {
                missing++;
            }
            counts.merge(c.category(), 1, Integer::sum);
            sb.append(String.join(",", csv(c.id()), c.type(), c.category().name(), csv(c.reason()), c.recommendation(), c.version(),
                    csv(c.edition()), c.namespace(), c.entities(), csv(c.uri()))).append('\n');
        }
        Path out = repo.resolve("docs/conformance/w3c-classification.csv");
        Files.createDirectories(out.getParent());
        Files.writeString(out, sb.toString());
        System.out.println("cases=" + cases.size() + " missingFiles=" + missing + " " + counts);
    }

    static String csv(String s) {
        return s.contains(",") || s.contains("\"") ? '"' + s.replace("\"", "\"\"") + '"' : s;
    }
}
