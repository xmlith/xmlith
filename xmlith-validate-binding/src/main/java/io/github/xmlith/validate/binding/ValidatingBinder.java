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
package io.github.xmlith.validate.binding;

import java.util.List;
import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.BindingOptions;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlCodec;
import io.github.xmlith.binding.spi.BindingReader;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.ValidationException;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationPolicy;
import io.github.xmlith.validate.ValidationReport;
import io.github.xmlith.validate.internal.RecordValidator;

/**
 * Single-traversal validate-and-bind: the engine parses once; the native {@link RecordSchema} validates each
 * event before the generated codec acts on it; objects are constructed only from validated content. No DOM, no
 * intermediate maps, no second parse. Immutable and thread-safe; every call has its own cursor and state.
 *
 * <p>Binding is raw: schema defaults are never substituted into bound objects.
 */
public final class ValidatingBinder {
    private final XmlEngine engine;
    private final CodecRegistry registry;
    private final RecordSchema schema;
    private final BindingOptions options;

    private ValidatingBinder(XmlEngine engine, CodecRegistry registry, RecordSchema schema, BindingOptions options) {
        this.engine = Objects.requireNonNull(engine);
        this.registry = Objects.requireNonNull(registry);
        this.schema = Objects.requireNonNull(schema);
        this.options = Objects.requireNonNull(options);
        if (options.maxDepth() > engine.limits().maxDepth()) {
            throw new IllegalArgumentException("BindingOptions.maxDepth exceeds the engine's maxDepth");
        }
    }

    public static ValidatingBinder of(XmlEngine engine, CodecRegistry registry, RecordSchema schema) {
        return new ValidatingBinder(engine, registry, schema, BindingOptions.defaults().withMaxDepth(Math.min(BindingOptions.DEFAULT_MAX_DEPTH,
                engine.limits().maxDepth())));
    }

    public static ValidatingBinder of(XmlEngine engine, CodecRegistry registry, RecordSchema schema, BindingOptions options) {
        return new ValidatingBinder(engine, registry, schema, options);
    }

    record Run(XmlCursor cursor, BindingReader in, ValidationTap tap, RecordSchema.Session session) {
    }

    Run open(XmlSource source, ValidationOptions o) {
        XmlCursor c = engine.open(source);
        try {
            RecordSchema.Session s = schema.session(c, o, engine.limits().maxTextLength());
            ValidationTap tap = new ValidationTap(s.validator(), s.memory());
            BindingReader in = new BindingReader(c, options.maxDepth(), options.maxListSize(), engine.limits().maxTextLength(), tap);
            return new Run(c, in, tap, s);
        } catch (RuntimeException | Error x) {
            c.close();
            throw x;
        }
    }

    /**
     * Validates the whole document against the native profile and binds the document element as {@code type}, in one
     * traversal, fail-fast. Returns only a completely validated, completely constructed object; a validation error
     * throws {@link ValidationException} (the partial object is discarded), a binding or kernel error its
     * {@code XmlException}.
     */
    public <T> T read(XmlSource source, Class<T> type) {
        XmlCodec<T> codec = registry.codec(type);
        XmlName root = codec.elementName();
        if (root == null) {
            throw new IllegalArgumentException(type.getName() + " has no root element mapping");
        }
        Run r = open(source, ValidationOptions.failFast());
        RecordValidator v = r.tap().v;
        try {
            v.beginDocument();
            r.tap().active = true;
            r.in().startDocument();
            if (!r.in().isElement(root.namespaceUri(), root.localName())) {
                throw r.in().error(XmlErrorCode.BIND_UNEXPECTED_ELEMENT, "document element is not {" + root.namespaceUri() + "}" + root.localName());
            }
            T value = codec.read(r.in());
            r.in().endDocument();
            if (!r.session().sink().errors().isEmpty()) {
                throw invalid(r, ValidationReport.DocumentValidation.INVALID, false, 1, 0);
            }
            return value;
        } catch (RecordValidator.Stop stop) {
            throw invalid(r, ValidationReport.DocumentValidation.INVALID, false, 1, 0);
        } finally {
            r.in().close();
        }
    }

    static ValidationException invalid(Run r, ValidationReport.DocumentValidation dv, boolean wellFormed, long seen, long valid) {
        return new ValidationException(new ValidationReport(ValidationReport.Status.INVALID, dv, wellFormed, seen, valid, 0,
                r.session().sink().errors(), r.session().sink().limitReached(), "native:NP-1+binding", null, -1));
    }

    /**
     * Streams every {@code type} record (its root element) whose ancestors are exactly {@code ancestors}, validated
     * against the record's global declaration and bound in one traversal. Policies: FAIL_FAST (first invalid record
     * terminates the stream with {@link ValidationException}) or RECORD_QUARANTINE (invalid or unbindable records are
     * excluded and reported; parsing continues). Records are provisional until {@link ValidatedRecordStream#isComplete()}.
     */
    public <T> ValidatedRecordStream<T> stream(XmlSource source, Class<T> type, List<XmlName> ancestors, ValidationOptions o) {
        if (o.policy() == ValidationPolicy.COLLECT_BOUNDED) {
            throw new IllegalArgumentException("fused streams support FAIL_FAST or RECORD_QUARANTINE (an invalid record is never bound)");
        }
        XmlCodec<T> codec = registry.codec(type);
        XmlName root = codec.elementName();
        if (root == null) {
            throw new IllegalArgumentException(type.getName() + " has no root element mapping");
        }
        Run r = open(source, o);
        if (!r.tap().v.declares(root.namespaceUri(), root.localName())) {
            r.in().close();
            throw new IllegalArgumentException("record element " + root + " is not a global element of the schema");
        }
        return new ValidatedRecordStream<>(r, codec, List.copyOf(ancestors), o);
    }
}
