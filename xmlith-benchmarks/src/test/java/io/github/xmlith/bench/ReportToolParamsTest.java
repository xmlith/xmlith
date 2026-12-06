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
package io.github.xmlith.bench;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The generic report handles P5/P6 parameter shapes (cell/row, dataset/n/row) without a fixture parameter. */
class ReportToolParamsTest {
    @Test
    void labelsForEveryParameterShape() {
        assertArrayEquals(new String[] {"C03-10M", "AALTO"}, ReportTool.fixtureAndEngine(Map.of("fixture", "C03-10M", "engine", "AALTO")));
        assertArrayEquals(new String[] {"C03-10M", "T1 NATIVE_FUSED"},
                ReportTool.fixtureAndEngine(Map.of("cell", "T1/C03-10M", "row", "NATIVE_FUSED")));
        assertArrayEquals(new String[] {"ORD-1M", "10 SAXON_HE"}, ReportTool.fixtureAndEngine(Map.of("dataset", "ORD-1M", "n", "10", "row", "SAXON_HE")));
    }

    @Test
    void markdownOfAP5ResultDoesNotFail(@TempDir Path dir) throws Exception {
        String one = "{\"benchmark\":\"io.github.xmlith.bench.B05Transform.run\",\"params\":{\"cell\":\"%s\",\"row\":\"%s\"},"
                + "\"primaryMetric\":{\"score\":100.0,\"scoreError\":1.0,\"scoreUnit\":\"us/op\",\"rawData\":[[99.0,101.0]]}}";
        Path j = dir.resolve("jmh.json");
        Files.writeString(j, "[" + String.format(one, "T1/C03-1M", "NATIVE_FUSED") + "," + String.format(one, "T2/C03-1M", "NATIVE_FUSED")
                + "]");
        List<ReportTool.Row> rows = ReportTool.parse(j);
        assertEquals(2, rows.size());
        String md = ReportTool.markdown(rows, "test");
        assertTrue(md.contains("T1 NATIVE_FUSED") && md.contains("T2 NATIVE_FUSED"), md);
    }
}
