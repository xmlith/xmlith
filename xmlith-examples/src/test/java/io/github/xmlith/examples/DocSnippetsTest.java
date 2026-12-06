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
package io.github.xmlith.examples;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Runs every documentation example class (README and documentation site). Each class's {@code main} executes its
 * snippets and fails on any unexpected result; {@code tools/docs/check-snippets.py} keeps the Markdown code blocks
 * identical to the tagged regions of these classes.
 */
class DocSnippetsTest {
    private static final List<String> PACKAGES = List.of("io.github.xmlith.examples.readme", "io.github.xmlith.examples.docs");

    @TestFactory
    Stream<DynamicTest> everyDocumentationExampleRuns() throws IOException, ClassNotFoundException {
        List<String> classes = new java.util.ArrayList<>();
        for (String p : PACKAGES) {
            Path dir = Path.of("src/main/java").resolve(p.replace('.', '/'));
            if (Files.isDirectory(dir)) {
                try (Stream<Path> s = Files.list(dir)) {
                    s.map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".java") && !n.equals("package-info.java"))
                            .sorted().forEach(n -> classes.add(p + "." + n.substring(0, n.length() - 5)));
                }
            }
        }
        // model types (records and classes used by the examples) have no main method and are not examples themselves
        List<String> examples = new java.util.ArrayList<>();
        for (String c : classes) {
            try {
                Method m = Class.forName(c).getDeclaredMethod("main", String[].class);
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    examples.add(c);
                }
            } catch (NoSuchMethodException modelType) {
                // not an example
            }
        }
        assertFalse(examples.isEmpty(), "no documentation example classes found");
        return examples.stream().map(c -> DynamicTest.dynamicTest(c, () -> {
            Method main = Class.forName(c).getMethod("main", String[].class);
            main.invoke(null, (Object) new String[0]);
        }));
    }
}
