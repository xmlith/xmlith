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
package io.github.xmlith.cli;

import java.nio.file.Files;
import java.nio.file.Path;

import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.ProviderSelection;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaDiagnostic;
import io.github.xmlith.validate.SchemaException;
import io.github.xmlith.validate.SchemaLimits;
import io.github.xmlith.validate.SchemaResolver;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;

/**
 * Schema options: {@code --schema XSD}, {@code --schema-root DIR} (repeatable; approved offline roots for
 * include/import - without it every reference is denied), {@code --max-errors N}. Secure by default: deny-all
 * resolution, default {@link SchemaLimits}, the JDK provider configured fail-closed by the library.
 */
final class Schemas {
    private Schemas() {
    }

    static void schemaOptions(Args.Spec s) {
        s.value("--schema").repeated("--schema-root").value("--max-errors");
    }

    static Path schemaPath(Args.Parsed p) throws CliException {
        String s = p.get("--schema");
        if (s == null) {
            return null;
        }
        Path path = Io.path("--schema", s);
        if (!Files.isRegularFile(path)) {
            throw CliException.of(new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read schema " + s + ": no such file",
                    XmlLocation.UNKNOWN));
        }
        return path;
    }

    static SchemaResolver resolver(Args.Parsed p) throws CliException {
        if (!p.has("--schema-root")) {
            return SchemaResolver.denyAll();
        }
        SchemaResolver.Builder b = SchemaResolver.offline();
        try {
            for (String r : p.all("--schema-root")) {
                b.approvedRoot(Io.path("--schema-root", r));
            }
            return b.build();
        } catch (IllegalArgumentException e) {
            throw CliException.usage("--schema-root: " + e.getMessage());
        } catch (XmlException e) {
            throw CliException.of(e);
        }
    }

    static int maxErrors(Args.Parsed p) throws CliException {
        int n = p.has("--max-errors") ? Args.intValue("--max-errors", p.get("--max-errors")) : ValidationOptions.DEFAULT_MAX_ERRORS;
        if (n < 1) {
            throw CliException.usage("--max-errors must be at least 1");
        }
        return n;
    }

    /** Native record-profile schema; compile diagnostics are emitted before the failure. */
    static RecordSchema nativeSchema(Path xsd, SchemaResolver r, Context ctx) throws CliException {
        try {
            return RecordSchema.compile(SchemaSource.path(xsd), r, SchemaLimits.defaults());
        } catch (SchemaException e) {
            throw schemaFailure(e, ctx, true);
        } catch (XmlException e) {
            throw CliException.of(e);
        }
    }

    /** JDK provider (bridge) schema. */
    static DocumentValidator jdkSchema(Path xsd, SchemaResolver r, Context ctx) throws CliException {
        try {
            return DocumentValidator.compile(SchemaSource.path(xsd), r, ProviderSelection.jdk(), SchemaLimits.defaults());
        } catch (SchemaException e) {
            throw schemaFailure(e, ctx, false);
        } catch (XmlException e) {
            throw CliException.of(e);
        }
    }

    private static CliException schemaFailure(SchemaException e, Context ctx, boolean nativeProfile) {
        for (SchemaDiagnostic d : e.diagnostics()) {
            ctx.diag.schemaDiagnostic(d);
        }
        XmlErrorCode c = e.code();
        if (nativeProfile && (c == XmlErrorCode.SCHEMA_UNSUPPORTED || c == XmlErrorCode.SCHEMA_NATIVE_REQUIRES_DOCUMENT
                || c == XmlErrorCode.SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC)) {
            ctx.diag.warning("the schema is outside the native record profile; validate it with --engine jdk (JDK provider bridge)");
        }
        return CliException.of(e);
    }
}
