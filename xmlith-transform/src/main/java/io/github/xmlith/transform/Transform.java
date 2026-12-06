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
package io.github.xmlith.transform;

import io.github.xmlith.project.Namespaces;

/**
 * Entry point of the native transform DSL - a builder over PathExpr v2 paths and expressions, not XSLT.
 *
 * <pre>{@code
 * TransformPlan p = Transform.records("/t:Transactions/t:Transaction", Namespaces.of("t", "urn:example:tx"))
 *         .filter("@currency = 'USD' and t:Amount > 100.00")
 *         .required("id", "t:Id", FieldType.LONG)
 *         .required("amount", "t:Amount", FieldType.DECIMAL)
 *         .field("currency", "@currency", FieldType.STRING)
 *         .derive("net", "t:Amount - t:Fee", FieldType.DECIMAL)
 *         .toNdjson();
 * }</pre>
 * Execution with publication semantics is in {@code xmlith-pipeline} ({@code Pipeline.run}).
 */
public final class Transform {
    private Transform() {
    }

    public static RecordTransform records(String recordPath, Namespaces ns) {
        return new RecordTransform(recordPath, ns);
    }

    public static RewriteTransform rewrite(Namespaces ns) {
        return new RewriteTransform(ns);
    }
}
