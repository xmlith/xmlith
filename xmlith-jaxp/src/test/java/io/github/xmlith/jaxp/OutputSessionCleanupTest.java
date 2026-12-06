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
package io.github.xmlith.jaxp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;

/** Staged file output leaves no staging name behind: after a no-clobber publish (the second hard link is removed) and after failures. */
class OutputSessionCleanupTest {
    static final String XSL = "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:output method='text'/>"
            + "<xsl:template match='/'><xsl:for-each select='//i'><xsl:value-of select='.'/></xsl:for-each></xsl:template></xsl:stylesheet>";
    static final byte[] DOC = "<r><i>a</i><i>b</i></r>".getBytes(StandardCharsets.UTF_8);

    static List<String> names(Path dir) throws Exception {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void noStagingNameAfterPublishOrFailure(@TempDir Path dir) throws Exception {
        JdkProvider p = JdkProvider.create(ProviderPolicy.secureDefaults());
        CompiledStylesheet s = p.compileStylesheet(XmlSource.bytes(XSL.getBytes(StandardCharsets.UTF_8)));
        Path out = dir.resolve("out.txt");
        s.transform(p.load(XmlSource.bytes(DOC)), Params.none(), OutputTarget.file(out));
        assertEquals(List.of("out.txt"), names(dir), "no-clobber publish: the staging link is removed");
        assertEquals("ab", Files.readString(out));
        s.transform(p.load(XmlSource.bytes(DOC)), Params.none(), OutputTarget.file(out, true));
        assertEquals(List.of("out.txt"), names(dir), "replace: atomic move, nothing left");
        assertEquals(ProviderErrorCode.OUTPUT_EXISTS, assertThrows(ProviderException.class,
                () -> s.transform(p.load(XmlSource.bytes(DOC)), Params.none(), OutputTarget.file(out))).code());
        assertEquals(List.of("out.txt"), names(dir), "refused publish leaves no staging file");
        JdkProvider tiny = JdkProvider.create(ProviderPolicy.builder().maxOutputBytes(1).build());
        CompiledStylesheet t = tiny.compileStylesheet(XmlSource.bytes(XSL.getBytes(StandardCharsets.UTF_8)));
        assertEquals(ProviderErrorCode.OUTPUT_LIMIT, assertThrows(ProviderException.class,
                () -> t.transform(tiny.load(XmlSource.bytes(DOC)), Params.none(), OutputTarget.file(dir.resolve("big.txt")))).code());
        assertEquals(List.of("out.txt"), names(dir), "output limit: neither target nor staging file");
    }
}
