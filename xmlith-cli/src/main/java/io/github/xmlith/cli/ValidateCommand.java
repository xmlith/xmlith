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

import java.nio.file.Path;
import java.util.List;

import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlName;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.ValidationError;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;

/** {@code xmlith validate}: XSD validation by the native record profile or the JDK provider bridge (explicit engine). */
final class ValidateCommand implements Command {
    @Override
    public String name() {
        return "validate";
    }

    @Override
    public String summary() {
        return "validate a document against an XSD (native record profile or JDK provider bridge)";
    }

    @Override
    public String help() {
        return """
                Usage: xmlith validate --schema XSD --input FILE|- [--engine native|jdk] [options]

                Validates the input against the schema. Errors are reported on standard error with their location
                (source:line:column, byte offset, element path, record number); standard output stays empty.

                Options:
                  --schema XSD               main schema document (required)
                  --engine native|jdk        native: Xmlith's native record profile (bounded memory; refuses schema
                                             features outside the profile, never silently falls back);
                                             jdk: the JDK's built-in XSD 1.0 validator fed by Xmlith's secure parser
                                             (whole documents; provider memory is not bounded by Xmlith). Default native.
                  --record PATH              native only: validate the records at PATH (e.g. /orders/order) instead of
                                             the whole document
                  --ns PREFIX=URI            namespace binding for --record (repeatable)
                  --policy fail-fast|collect|quarantine
                                             stop at the first error, collect up to --max-errors (default), or quarantine
                                             invalid records (native --record only)
                  --max-errors N             errors reported before stopping (default 100)
                  --schema-root DIR          approved directory for xs:include/xs:import (repeatable; default: deny all)
                %s%s
                Exit codes: 0 valid, 1 invalid or rejected input (also: VALID_WITH_REJECTS), 2 usage, 3 I/O, 4 limit,
                130 cancelled.

                Examples:
                  xmlith validate --schema orders.xsd --input orders.xml
                  xmlith validate --engine jdk --schema full.xsd --input doc.xml --format json
                  xmlith validate --schema order.xsd --record /orders/order --policy quarantine --input orders.xml.gz
                """.formatted(HelpText.INPUT, HelpText.LIMITS);
    }

    @Override
    public void options(Args.Spec s) {
        Io.inputOptions(s);
        Io.limitOptions(s);
        Schemas.schemaOptions(s);
        Records.namespaceOptions(s);
        s.value("--engine").value("--record").value("--policy");
    }

    @Override
    public int run(Args.Parsed p, Context ctx) throws CliException {
        String engineName = Args.choice("--engine", p.get("--engine", "native"), "native", "jdk");
        String policy = Args.choice("--policy", p.get("--policy", "collect"), "fail-fast", "collect", "quarantine");
        Path xsd = Schemas.schemaPath(p);
        if (xsd == null) {
            throw CliException.usage("--schema is required");
        }
        boolean jdk = engineName.equals("jdk");
        if (jdk) {
            p.refuse("with --engine jdk (the JDK provider validates whole documents)", "--record");
            if (policy.equals("quarantine")) {
                throw CliException.usage("--policy quarantine needs --engine native and --record");
            }
        }
        if (policy.equals("quarantine") && !p.has("--record")) {
            throw CliException.usage("--policy quarantine needs --record");
        }
        Namespaces ns = Records.namespaces(p);
        RecordSelection selection = RecordSelection.document();
        if (p.has("--record")) {
            List<XmlName> steps = Records.simplePath("--record", p.get("--record"), ns);
            selection = RecordSelection.records(steps.subList(0, steps.size() - 1), steps.get(steps.size() - 1));
        }
        int maxErrors = Schemas.maxErrors(p);
        ValidationOptions opts = switch (policy) {
            case "fail-fast" -> ValidationOptions.failFast();
            case "quarantine" -> ValidationOptions.quarantine(maxErrors);
            default -> ValidationOptions.collect(maxErrors);
        };
        XmlLimits limits = Io.limits(p);
        Io.Input in = Io.input(p, ctx.stdin);
        ctx.source = in.name;
        XmlEngine engine = XmlEngine.builder().limits(limits).build();
        ValidationReport r;
        String engineLabel;
        if (jdk) {
            DocumentValidator dv = Schemas.jdkSchema(xsd, Schemas.resolver(p), ctx);
            engineLabel = "jdk provider " + dv.provider().name();
            r = dv.validate(engine, in.streamingSource(ctx.cancel), opts);
        } else {
            RecordSchema rs = Schemas.nativeSchema(xsd, Schemas.resolver(p), ctx);
            engineLabel = "native record profile";
            try {
                r = rs.validate(engine, in.streamingSource(ctx.cancel), selection, opts);
            } catch (IllegalArgumentException e) {
                throw CliException.usage(e.getMessage());
            }
        }
        for (ValidationError e : r.errors()) {
            ctx.diag.validationError(e, in.name);
        }
        if (r.status() == ValidationReport.Status.FAILED) {
            throw CliException.of(r.failure());
        }
        int exit = r.status() == ValidationReport.Status.VALID ? ExitCodes.OK : ExitCodes.INVALID;
        String scope = selection.isDocument() ? "document" : r.recordsSeen() + " records";
        String human = in.name + ": " + r.status() + " (" + engineLabel + ", " + scope
                + (r.errors().isEmpty() ? "" : ", " + r.errors().size() + " error(s)" + (r.errorLimitReached() ? ", error limit reached" : ""))
                + (r.recordsQuarantined() > 0 ? ", " + r.recordsQuarantined() + " quarantined" : "") + ")";
        ctx.diag.result(r.status().name(), exit, new Json().put("engine", jdk ? "jdk" : "native").put("source", in.name)
                .put("documentValidation", r.documentValidation().name()).put("wellFormed", r.documentWellFormed())
                .put("recordsSeen", r.recordsSeen()).put("recordsValid", r.recordsValid()).put("recordsQuarantined", r.recordsQuarantined())
                .put("errors", r.errors().size()).put("errorLimitReached", r.errorLimitReached()), human, true);
        return exit;
    }
}
