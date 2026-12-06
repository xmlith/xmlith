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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every example runs and prints its documented result (docs/migration/index.md). */
class ExamplesTest {
    @Test
    void ex01StaxToNative() throws Exception {
        assertEquals("jdk=[9.50, 3.00] native-stax=[9.50, 3.00] cursor-elements=5 extraction={\"id\":1,\"total\":9.50}|{\"id\":2,\"total\":3.00}",
                Ex01StaxToNative.run());
    }

    @Test
    void ex02JaxbToCodecs() throws Exception {
        String r = Ex02JaxbToCodecs.run();
        assertEquals("codec=Book[b1, XML & you, 12.50] equalsRi=true equalsBridge=true", r.substring(0, r.indexOf(" written=")));
    }

    @Test
    void ex03ValidateAndBind() {
        assertEquals("valid=Book[1, T, 1.25] invalid=DOCUMENT_VALIDATION", Ex03ValidateAndBind.run());
    }

    @Test
    void ex04DomXPathToNative() throws Exception {
        assertEquals("dom-xpath=[A, B] native-streaming=[A, B] native-indexed=[A, B] plan=STREAMABLE", Ex04DomXPathToNative.run());
    }

    @Test
    void ex05LargeFileStreaming(@TempDir Path dir) throws Exception {
        assertEquals("committed=true records=50000 lines=50000", Ex05LargeFileStreaming.run(dir));
    }

    @Test
    void ex06AsyncAndParallel() throws Exception {
        String r = Ex06AsyncAndParallel.run();
        assertEquals("async-start-elements=4001 parallel-equals-sequential=true", r.substring(0, r.indexOf(" bytes=")));
    }

    @Test
    void ex07TypedOutputs(@TempDir Path dir) throws Exception {
        assertEquals("arrow=2/2 parquet=2/2 jdbc=2/2", Ex07TypedOutputs.run(dir));
    }

    @Test
    void ex08CheckpointedBatches(@TempDir Path dir) throws Exception {
        assertEquals("first=COMPLETE batches=10 rows=1000 rerun-committed=0 rerun-verified=10", Ex08CheckpointedBatches.run(dir));
    }

    @Test
    void ex09SaxToNative() throws Exception {
        assertEquals("jdk=[1, 2] native-sax=[1, 2] cursor=[1, 2] xxe=rejected", Ex09SaxToNative.run());
    }

    @Test
    void ex10XsltAndXPathProviders() {
        assertEquals("xpath-jdk=9.5 xpath-saxon=[1, 2] xslt1-jdk=ids:1;2; xslt3-saxon=1=9.50,2=3.00 jdk-on-xslt3=XSLT_INVALID "
                + "document()=RESOLUTION_DENIED native-csv=id|1|2", Ex10XsltAndXPathProviders.run());
    }

    @Test
    void exConcurrency(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        assertTrue(ExConcurrency.a().startsWith("A book="));
        assertEquals("B parallel(4) records=50000", ExConcurrency.b().replaceAll(" bytes=.*", ""));
        assertEquals("C virtual threads=32 records=16000", ExConcurrency.c());
        assertEquals("D documents=128 in-flight<=8 records=25600", ExConcurrency.d());
        assertEquals("E jobs=6 concurrent-db-runs<=2 rows=18000/18000", ExConcurrency.e(dir));
    }
}
