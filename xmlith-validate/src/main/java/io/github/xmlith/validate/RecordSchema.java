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
package io.github.xmlith.validate;

import java.util.List;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.internal.CompiledSchema;
import io.github.xmlith.validate.internal.ErrorSink;
import io.github.xmlith.validate.internal.NativeCompiler;
import io.github.xmlith.validate.internal.NativeRun;
import io.github.xmlith.validate.internal.RecordValidator;
import io.github.xmlith.validate.internal.Reservation;

/**
 * Native compiled record validation, profile NP-1 (docs/guides/xsd-validation.md).
 * Immutable and thread-safe; every {@code validate} call has its own bounded execution state.
 *
 * <p>Compilation rejects every construct outside the profile and every document-wide constraint
 * ({@code SCHEMA_NATIVE_REQUIRES_DOCUMENT}); native validity is local validity, equal to XSD validity for accepted
 * schemas (differentially tested against the JDK provider).
 */
public final class RecordSchema {
    private final CompiledSchema schema;

    private RecordSchema(CompiledSchema schema) {
        this.schema = schema;
    }

    public static RecordSchema compile(SchemaSource main, SchemaResolver resolver, SchemaLimits limits) {
        return new RecordSchema(NativeCompiler.compile(main, resolver, limits));
    }

    /** Deny-all resolution and default limits. */
    public static RecordSchema compile(SchemaSource main) {
        return compile(main, SchemaResolver.denyAll(), SchemaLimits.defaults());
    }

    public ValidationReport validate(XmlEngine engine, XmlSource source, RecordSelection selection, ValidationOptions options) {
        return NativeRun.run(schema, engine, source, selection, options);
    }

    /** Global element declarations (possible document or record elements). */
    public List<XmlName> globalElements() {
        return schema.globalElements();
    }

    public List<String> schemaDocuments() {
        return schema.documents();
    }

    /** Canonical, deterministic description of the compiled plan. */
    public String describe() {
        return schema.describe();
    }

    /**
     * SPI for {@code xmlith-validate-binding} (fused validate-, -bind); not for applications. Creates an
     * execution session over {@code cursor} that does not register its own lease-end hook: the caller must call
     * {@code Reservation.release()} at lease end.
     */
    public Session session(XmlCursor cursor, ValidationOptions options, int maxTextLength) {
        ErrorSink sink = new ErrorSink(options);
        Reservation mem = Reservation.attach(cursor, false);
        return new Session(new RecordValidator(schema, sink, mem, cursor, maxTextLength), sink, mem);
    }

    /**
     * SPI for parallel workers: a session whose validator is bound to each record's fragment cursor by
     * {@code validator().rebind(...)}, reserving in {@code budget} (the worker partition), with a per-record error sink.
     */
    public Session workerSession(ValidationOptions options, int maxTextLength, io.github.xmlith.core.internal.MemoryBudget budget) {
        ErrorSink sink = new ErrorSink(options);
        Reservation mem = Reservation.of(budget);
        return new Session(new RecordValidator(schema, sink, mem, null, maxTextLength), sink, mem);
    }

    /** Fusion session handle (SPI). */
    public record Session(RecordValidator validator, ErrorSink sink, Reservation memory) {
    }
}
