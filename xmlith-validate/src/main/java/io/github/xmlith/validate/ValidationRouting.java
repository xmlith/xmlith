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

import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * Explicit routing between native record validation and full document validation. A schema the native
 * profile refuses (document-wide constraints, unsupported constructs) is routed to {@link DocumentValidator} only if
 * the caller permits it; invalid schemas, denied resolution and limits are never routed. Never silent:
 * {@link Plan#explain()} states the route and every reason.
 */
public final class ValidationRouting {
    private ValidationRouting() {
    }

    public enum Route { NATIVE_RECORD, DOCUMENT_PROVIDER }

    public record Plan(Route route, RecordSchema nativeSchema, DocumentValidator document, List<SchemaDiagnostic> reasons) {
        public Plan {
            reasons = List.copyOf(reasons);
        }

        public String explain() {
            StringBuilder b = new StringBuilder("route=").append(route);
            if (route == Route.DOCUMENT_PROVIDER) {
                b.append(" provider=").append(document.provider().factoryClass()).append("; native profile refused:");
                for (SchemaDiagnostic d : reasons) {
                    b.append("\n  ").append(d);
                }
            } else {
                b.append(" (native profile NP-1, local constraints only)");
            }
            return b.toString();
        }

        /** Validates the whole document on the planned route. */
        public ValidationReport validateDocument(XmlEngine engine, XmlSource source, ValidationOptions options) {
            return route == Route.NATIVE_RECORD ? nativeSchema.validate(engine, source, RecordSelection.document(), options)
                    : document.validate(engine, source, options);
        }
    }

    private static boolean routable(XmlErrorCode c) {
        return c == XmlErrorCode.SCHEMA_NATIVE_REQUIRES_DOCUMENT || c == XmlErrorCode.SCHEMA_UNSUPPORTED
                || c == XmlErrorCode.SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC;
    }

    public static Plan plan(SchemaSource main, SchemaResolver resolver, SchemaLimits limits, boolean allowProviderRoute) {
        try {
            return new Plan(Route.NATIVE_RECORD, RecordSchema.compile(main, resolver, limits), null, List.of());
        } catch (SchemaException e) {
            for (SchemaDiagnostic d : e.diagnostics()) {
                if (!routable(d.code())) {
                    throw e;
                }
            }
            if (!allowProviderRoute) {
                throw e;
            }
            List<SchemaDiagnostic> reasons = new ArrayList<>(e.diagnostics());
            return new Plan(Route.DOCUMENT_PROVIDER, null, DocumentValidator.compile(main, resolver, ProviderSelection.jdk(), limits), reasons);
        }
    }
}
