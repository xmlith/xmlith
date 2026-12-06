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

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import io.github.xmlith.XmlSource;
import io.github.xmlith.bench.bind.orders.OrdersModel;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;

/**
 * P4-v1 cold costs (reported, not gated): schema compilation per capability and first use (compile + validate one
 * small document) in a fresh JVM. SingleShotTime, 10 forks, no warmup.
 */
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Fork(value = 10, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 0)
@Measurement(iterations = 1)
@State(Scope.Benchmark)
public class B04SchemaCompile {
    @Param({"tx", "orders", "attr", "nest"})
    public String schema;

    @Param({"NATIVE_COMPILE", "JDK_COMPILE", "DOCUMENT_VALIDATOR_COMPILE", "NATIVE_FIRST_USE", "JDK_FIRST_USE"})
    public String op;

    private byte[] xsd;
    private byte[] small;

    @Setup
    public void setup() {
        xsd = P4Fixtures.schema(schema);
        small = switch (schema) {
            case "tx" -> {
                String s = new String(P4Fixtures.load("C03-1M"), StandardCharsets.UTF_8);
                int end = s.indexOf("</t:Transaction>") + "</t:Transaction>".length();
                yield (s.substring(0, end) + "\n</t:Transactions>\n").getBytes(StandardCharsets.UTF_8);
            }
            case "orders" -> OrdersModel.generate(2101, 4096);
            case "attr" -> P4Fixtures.attr(4101, 4096);
            default -> P4Fixtures.nest(4201, 8192);
        };
    }

    @Benchmark
    public Object run() throws Exception {
        SchemaSource src = SchemaSource.bytes(xsd, schema + ".xsd");
        return switch (op) {
            case "NATIVE_COMPILE" -> RecordSchema.compile(src);
            case "JDK_COMPILE" -> P4Rows.jdkSchema(xsd);
            case "DOCUMENT_VALIDATOR_COMPILE" -> DocumentValidator.compile(src);
            case "NATIVE_FIRST_USE" -> RecordSchema.compile(src).validate(XmlEngine.secure(), XmlSource.bytes(small), RecordSelection.document(),
                    ValidationOptions.failFast()).requireValid();
            default -> {
                javax.xml.validation.Validator v = P4Rows.jdkSchema(xsd).newValidator();
                v.validate(new javax.xml.transform.stream.StreamSource(new java.io.ByteArrayInputStream(small)));
                yield v;
            }
        };
    }
}
