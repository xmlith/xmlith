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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.AsyncXmlFeeder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Async and parallel execution: a non-blocking feeder (bytes arrive in arbitrary chunks, e.g. from a network callback)
 * and parallel record execution whose ordered output equals the sequential run byte for byte.
 */
public final class Ex06AsyncAndParallel {
    public static String run() throws Exception {
        StringBuilder b = new StringBuilder("<feed>");
        for (int i = 0; i < 2000; i++) {
            b.append("<r id='").append(i).append("'><v>").append(i * 7).append("</v></r>");
        }
        byte[] xml = b.append("</feed>").toString().getBytes(StandardCharsets.UTF_8);
        int starts = 0;
        int pos = 0;
        try (AsyncXmlFeeder f = XmlEngine.secure().openAsync()) {
            loop:
            while (true) {
                switch (f.poll()) {
                    case EVENT -> {
                        if (f.cursor().event() == XmlEvent.START_ELEMENT) {
                            starts++;
                        }
                    }
                    case NEED_INPUT -> {
                        if (pos == xml.length) {
                            f.endOfInput();
                        } else {
                            int chunk = Math.min(37, xml.length - pos); // arbitrary chunk boundaries
                            pos += f.feed(xml, pos, chunk);
                        }
                    }
                    case END -> {
                        break loop;
                    }
                }
            }
        }
        TransformPlan plan = Transform.records("/feed/r", Namespaces.none()).required("id", "@id", FieldType.LONG).field("v", "v", FieldType.LONG)
                .toNdjson();
        ByteArrayOutputStream seq = new ByteArrayOutputStream();
        Pipeline.run(XmlEngine.secure(), plan, XmlSource.bytes(xml), OutputTarget.stream(seq), PipelineOptions.provisional());
        ByteArrayOutputStream par = new ByteArrayOutputStream();
        Pipeline.run(XmlEngine.secure(), plan, XmlSource.bytes(xml), OutputTarget.stream(par), PipelineOptions.provisional()
                .parallel(ParallelOptions.workers(4)));
        return "async-start-elements=" + starts + " parallel-equals-sequential=" + java.util.Arrays.equals(seq.toByteArray(), par.toByteArray())
                + " bytes=" + seq.size();
    }

    public static void main(String[] args) throws Exception {
        System.out.println(run());
    }
}
