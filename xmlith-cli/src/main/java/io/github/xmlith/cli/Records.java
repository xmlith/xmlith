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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.github.xmlith.XmlName;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Variables;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.JsonOptions;
import io.github.xmlith.transform.OnError;
import io.github.xmlith.transform.RecordTransform;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.transform.XmlRecordOptions;

/**
 * Builds a native record transform ({@link Transform#records}) from options. The CLI only maps options onto the
 * library builder; compilation, typing and every check stay in the library.
 *
 * <pre>
 * --record PATH                  record path (PathExpr v2), e.g. /orders/order
 * --field NAME[:TYPE]=PATH       optional field (0..1); TYPE default string
 * --required NAME[:TYPE]=PATH    required field (1..1)
 * --derive NAME:TYPE=EXPR        derived value (TYPE decimal|string|boolean)
 * --constant NAME=VALUE          constant column
 * --filter EXPR                  record filter
 * --var NAME[:TYPE]=VALUE        typed variable ($NAME) for filter/derive (TYPE string|decimal|boolean)
 * --ns PREFIX=URI                namespace binding for every expression
 * --on-error fail|reject         contract/conversion errors fail the run (default) or reject the record
 * </pre>
 */
final class Records {
    private Records() {
    }

    static void namespaceOptions(Args.Spec s) {
        s.repeated("--ns");
    }

    static void variableOptions(Args.Spec s) {
        s.repeated("--var");
    }

    static void recordOptions(Args.Spec s) {
        s.value("--record").repeated("--field").repeated("--required").repeated("--derive").repeated("--constant").value("--filter")
                .value("--on-error");
    }

    static void csvOptions(Args.Spec s) {
        s.value("--csv-delimiter").flag("--csv-no-header").flag("--csv-lf").flag("--csv-neutralize-formulas");
    }

    static void xmlOptions(Args.Spec s) {
        s.value("--xml-root").value("--xml-record");
    }

    static Namespaces namespaces(Args.Parsed p) throws CliException {
        List<String> pairs = new ArrayList<>();
        for (String v : p.all("--ns")) {
            int eq = v.indexOf('=');
            if (eq <= 0 || eq == v.length() - 1) {
                throw CliException.usage("--ns: expected PREFIX=URI");
            }
            pairs.add(v.substring(0, eq));
            pairs.add(v.substring(eq + 1));
        }
        try {
            return pairs.isEmpty() ? Namespaces.none() : Namespaces.of(pairs.toArray(String[]::new));
        } catch (IllegalArgumentException e) {
            throw CliException.usage("--ns: " + e.getMessage());
        }
    }

    /** Declared variables and their values ({@code --var NAME[:TYPE]=VALUE}). */
    record Vars(Variables declared, Bindings values) {
    }

    static Vars variables(Args.Parsed p) throws CliException {
        Variables d = Variables.none();
        Bindings b = Bindings.none();
        try {
            for (String v : p.all("--var")) {
                Named n = named("--var", v, true);
                String type = n.type() == null ? "string" : n.type();
                switch (type) {
                    case "string" -> {
                        d = d.string(n.name());
                        b = b.with(n.name(), n.value());
                    }
                    case "decimal" -> {
                        BigDecimal dec;
                        try {
                            dec = new BigDecimal(n.value());
                        } catch (NumberFormatException e) {
                            throw CliException.usage("--var " + n.name() + ": not a decimal");
                        }
                        d = d.decimal(n.name());
                        b = b.with(n.name(), dec);
                    }
                    case "boolean" -> {
                        if (!n.value().equals("true") && !n.value().equals("false")) {
                            throw CliException.usage("--var " + n.name() + ": expected true or false");
                        }
                        d = d.bool(n.name());
                        b = b.with(n.name(), Boolean.parseBoolean(n.value()));
                    }
                    default -> throw CliException.usage("--var " + n.name() + ": type must be string, decimal or boolean");
                }
            }
        } catch (IllegalArgumentException e) {
            throw CliException.usage("--var: " + e.getMessage());
        }
        return new Vars(d, b);
    }

    /** The record transform (not yet compiled to an output format). */
    static RecordTransform transform(Args.Parsed p, Namespaces ns, Vars vars) throws CliException {
        String record = p.require("--record", "the record path, e.g. /orders/order");
        List<Args.Occurrence> cols = p.inOrder("--field", "--required", "--derive", "--constant");
        if (cols.isEmpty()) {
            throw CliException.usage("at least one --field, --required, --derive or --constant is required");
        }
        try {
            RecordTransform t = Transform.records(record, ns);
            for (Args.Occurrence o : cols) {
                switch (o.name()) {
                    case "--field", "--required" -> {
                        Named n = named(o.name(), o.value(), true);
                        FieldSpec f = FieldSpec.of(n.name(), n.value(), fieldType(o.name(), n.type()));
                        t.field(o.name().equals("--required") ? f.required() : f);
                    }
                    case "--derive" -> {
                        Named n = named(o.name(), o.value(), true);
                        if (n.type() == null) {
                            throw CliException.usage("--derive " + n.name() + ": a type is required (NAME:decimal|string|boolean=EXPR)");
                        }
                        t.derive(n.name(), n.value(), fieldType(o.name(), n.type()));
                    }
                    default -> {
                        Named n = named(o.name(), o.value(), false);
                        t.constant(n.name(), n.value());
                    }
                }
            }
            if (p.has("--filter")) {
                t.filter(p.get("--filter"));
            }
            if (!vars.declared().declared().isEmpty()) {
                t.variables(vars.declared());
            }
            String onError = Args.choice("--on-error", p.get("--on-error", "fail"), "fail", "reject");
            t.onError(onError.equals("reject") ? OnError.REJECT_RECORD : OnError.FAIL);
            return t;
        } catch (IllegalArgumentException e) {
            throw CliException.usage(e.getMessage());
        }
    }

    /** Compiles the transform to a serialized format (ndjson, json, csv, xml) or to a record sink (typed outputs). */
    static TransformPlan compile(RecordTransform t, String format, Args.Parsed p) throws CliException {
        try {
            return switch (format) {
                case "ndjson" -> t.toNdjson();
                case "json" -> t.toJson(JsonOptions.jsonArray());
                case "csv" -> t.toCsv(csv(p));
                case "xml" -> t.toXml(XmlRecordOptions.of(p.get("--xml-root", "records"), p.get("--xml-record", "record")));
                case "sink" -> t.toSink();
                default -> throw CliException.usage("unsupported output format " + format);
            };
        } catch (IllegalArgumentException e) {
            throw CliException.usage(e.getMessage());
        }
    }

    private static CsvOptions csv(Args.Parsed p) throws CliException {
        CsvOptions o = CsvOptions.rfc4180();
        if (p.has("--csv-delimiter")) {
            String d = p.get("--csv-delimiter");
            char c;
            if (d.equals("tab") || d.equals("\\t")) {
                c = '\t';
            } else if (d.length() == 1) {
                c = d.charAt(0);
            } else {
                throw CliException.usage("--csv-delimiter: one character (or 'tab')");
            }
            o = o.withDelimiter(c);
        }
        if (p.has("--csv-no-header")) {
            o = o.withoutHeader();
        }
        if (p.has("--csv-lf")) {
            o = o.withLineSeparator("\n");
        }
        if (p.has("--csv-neutralize-formulas")) {
            o = o.withFormulaNeutralization();
        }
        return o;
    }

    static FieldType fieldType(String option, String t) throws CliException {
        if (t == null) {
            return FieldType.STRING;
        }
        String n = t.toUpperCase(Locale.ROOT).replace('-', '_');
        n = switch (n) {
            case "DATETIME" -> "DATE_TIME";
            case "OFFSETDATETIME" -> "OFFSET_DATE_TIME";
            case "BIGINTEGER" -> "BIG_INTEGER";
            case "INTEGER" -> "INT";
            case "BOOL" -> "BOOLEAN";
            default -> n;
        };
        try {
            return FieldType.valueOf(n);
        } catch (IllegalArgumentException e) {
            throw CliException.usage(option + ": unknown type '" + t + "' (string, int, long, big-integer, decimal, double, boolean, date, "
                    + "date-time, offset-date-time)");
        }
    }

    /** {@code NAME[:TYPE]=VALUE}. */
    record Named(String name, String type, String value) {
    }

    static Named named(String option, String v, boolean typed) throws CliException {
        int eq = v.indexOf('=');
        if (eq <= 0) {
            throw CliException.usage(option + ": expected NAME" + (typed ? "[:TYPE]" : "") + "=VALUE");
        }
        String left = v.substring(0, eq);
        String value = v.substring(eq + 1);
        String type = null;
        int colon = left.indexOf(':');
        if (colon >= 0) {
            if (!typed) {
                throw CliException.usage(option + ": expected NAME=VALUE");
            }
            type = left.substring(colon + 1).toLowerCase(Locale.ROOT);
            left = left.substring(0, colon);
        }
        if (left.isEmpty() || (typed && value.isEmpty())) {
            throw CliException.usage(option + ": expected NAME" + (typed ? "[:TYPE]" : "") + "=VALUE");
        }
        return new Named(left, type, value);
    }

    /**
     * A simple absolute element path {@code /a/p:b/c} as names (validate --record): every step a QName resolved with
     * the {@code --ns} bindings (no prefix = no namespace).
     */
    static List<XmlName> simplePath(String option, String path, Namespaces ns) throws CliException {
        if (!path.startsWith("/") || path.startsWith("//") || path.endsWith("/")) {
            throw CliException.usage(option + ": expected an absolute element path like /orders/order");
        }
        List<XmlName> out = new ArrayList<>();
        for (String step : path.substring(1).split("/", -1)) {
            if (step.isEmpty() || step.contains("[") || step.contains("@") || step.contains("*")) {
                throw CliException.usage(option + ": only plain element names are allowed in steps (got '" + step + "')");
            }
            int c = step.indexOf(':');
            if (c < 0) {
                out.add(XmlName.local(step));
            } else {
                String prefix = step.substring(0, c);
                String uri = ns.uriFor(prefix);
                if (uri == null) {
                    throw CliException.usage(option + ": prefix '" + prefix + "' is not bound (use --ns " + prefix + "=URI)");
                }
                out.add(new XmlName(uri, step.substring(c + 1), prefix));
            }
        }
        return out;
    }
}
