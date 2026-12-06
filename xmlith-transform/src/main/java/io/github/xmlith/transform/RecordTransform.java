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

import java.util.Objects;
import java.util.function.Consumer;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.QueryLimits;
import io.github.xmlith.query.Variables;
import io.github.xmlith.transform.internal.RecordCompiler;

/**
 * Builder of a record transform: records at an absolute child path, an optional filter, typed output
 * columns, and an output format. {@code compile} returns an immutable {@link TransformPlan}.
 */
public final class RecordTransform extends Fields {
    final String recordPath;
    final Namespaces ns;
    String filter;
    Variables variables = Variables.none();
    OnError onError = OnError.FAIL;
    boolean lossy;
    String explode;
    QueryLimits limits = QueryLimits.defaults();

    RecordTransform(String recordPath, Namespaces ns) {
        this.recordPath = Objects.requireNonNull(recordPath, "recordPath");
        this.ns = Objects.requireNonNull(ns, "namespaces");
    }

    public RecordTransform filter(String expression) {
        this.filter = Objects.requireNonNull(expression);
        return this;
    }

    public RecordTransform variables(Variables v) {
        this.variables = Objects.requireNonNull(v);
        return this;
    }

    public RecordTransform onError(OnError e) {
        this.onError = Objects.requireNonNull(e);
        return this;
    }

    /** Allows lossy rules (first(), concatText()) - every one is listed in explain(). */
    public RecordTransform lossy() {
        this.lossy = true;
        return this;
    }

    /** CSV: one row per item of the named group, parent columns repeated. */
    public RecordTransform explode(String groupName) {
        this.explode = Objects.requireNonNull(groupName);
        return this;
    }

    public RecordTransform limits(QueryLimits l) {
        this.limits = Objects.requireNonNull(l);
        return this;
    }

    @Override
    public RecordTransform field(FieldSpec spec) {
        super.field(spec);
        return this;
    }

    @Override
    public RecordTransform field(String name, String path, FieldType type) {
        super.field(name, path, type);
        return this;
    }

    @Override
    public RecordTransform required(String name, String path, FieldType type) {
        super.required(name, path, type);
        return this;
    }

    @Override
    public RecordTransform group(String name, String path, int min, int max, Consumer<Fields> body) {
        super.group(name, path, min, max, body);
        return this;
    }

    @Override
    public RecordTransform derive(String name, String expression, FieldType type) {
        super.derive(name, expression, type);
        return this;
    }

    @Override
    public RecordTransform constant(String name, String value) {
        super.constant(name, value);
        return this;
    }

    public TransformPlan toNdjson() {
        return toJson(JsonOptions.ndjson());
    }

    public TransformPlan toJson(JsonOptions o) {
        return RecordCompiler.compile(this, TransformPlan.Format.JSON, Objects.requireNonNull(o));
    }

    public TransformPlan toCsv(CsvOptions o) {
        return RecordCompiler.compile(this, TransformPlan.Format.CSV, Objects.requireNonNull(o));
    }

    public TransformPlan toXml(XmlRecordOptions o) {
        return RecordCompiler.compile(this, TransformPlan.Format.XML, Objects.requireNonNull(o));
    }

    /** Records delivered to a caller {@link RecordSink} (no serialization). */
    public TransformPlan toSink() {
        return RecordCompiler.compile(this, TransformPlan.Format.SINK, null);
    }

    public String recordPath() {
        return recordPath;
    }

    public Namespaces namespaces() {
        return ns;
    }

    public String filterExpression() {
        return filter;
    }

    public Variables declaredVariables() {
        return variables;
    }

    public OnError errorPolicy() {
        return onError;
    }

    public boolean isLossy() {
        return lossy;
    }

    public String explodeGroup() {
        return explode;
    }

    public QueryLimits queryLimits() {
        return limits;
    }
}
