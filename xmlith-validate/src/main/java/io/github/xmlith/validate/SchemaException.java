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
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/** Schema compilation failed (invalid, unsupported, denied, cyclic, limit). Carries every diagnostic found, in order. */
public final class SchemaException extends XmlException {
    private static final long serialVersionUID = 1L;
    private final transient List<SchemaDiagnostic> diagnostics;

    public SchemaException(List<SchemaDiagnostic> diagnostics, long limit, Throwable cause) {
        super(diagnostics.get(0).code(), summary(diagnostics), new XmlLocation(-1, diagnostics.get(0).line(), diagnostics.get(0).column()),
                limit, cause);
        this.diagnostics = List.copyOf(diagnostics);
    }

    public SchemaException(SchemaDiagnostic d) {
        this(List.of(d), -1, null);
    }

    private static String summary(List<SchemaDiagnostic> ds) {
        return ds.get(0) + (ds.size() > 1 ? " (+" + (ds.size() - 1) + " more)" : "");
    }

    public List<SchemaDiagnostic> diagnostics() {
        return diagnostics;
    }
}
