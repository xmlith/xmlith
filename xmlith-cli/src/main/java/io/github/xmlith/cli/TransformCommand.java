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
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.RecordTransform;
import io.github.xmlith.transform.TransformPlan;

/**
 * {@code xmlith transform}: native record transform to NDJSON, JSON, CSV or XML records with STAGED publication.
 * {@code --xslt FILE --provider jdk|saxon} is the extension point for the XSLT provider bridges ({@link XsltProviders}).
 */
final class TransformCommand implements Command {
    @Override
    public String name() {
        return "transform";
    }

    @Override
    public String summary() {
        return "native record transform to NDJSON/JSON/CSV/XML records (STAGED publication)";
    }

    @Override
    public String help() {
        return """
                Usage: xmlith transform --input FILE|- --record PATH --field NAME[:TYPE]=PATH ... [--to FORMAT] [options]
                       xmlith transform --xslt STYLESHEET --provider jdk|saxon --input FILE|- [--output FILE|-]

                Selects records and writes one output record per input record. Output is STAGED by default: nothing
                is written unless the whole document is well-formed, valid (with --schema) and every record converts;
                a file output is published atomically and an existing file is never replaced without --overwrite.

                Options:
                  --to ndjson|json|csv|xml   output format (default ndjson; json = one JSON array)
                %s%s%s%s
                XSLT (provider bridges):
                  --xslt STYLESHEET          run an XSLT stylesheet through a provider bridge instead of a record
                                             transform
                  --provider jdk|saxon       XSLT provider (default jdk: JDK XSLT 1.0, built in). saxon: Saxon HE
                                             XSLT 3.0 (non-streaming), needs xmlith-saxon and Saxon-HE in lib/,
                                             otherwise exit 6 (UNAVAILABLE). Never a fallback between providers.
                  --param NAME=VALUE         stylesheet parameter (string; repeatable)
                  --stylesheet-root DIR      approve xsl:import/xsl:include of files inside DIR (default: every
                                             module is denied; documents, text and network stay denied)

                Examples:
                  xmlith transform -i orders.xml --record /orders/order --required id:long=@id \\
                      --field amount:decimal=amount --field note=note -o orders.ndjson
                  xmlith transform -i tx.xml --ns t=urn:example:tx --record /t:Transactions/t:Transaction \\
                      --field ref=t:Reference --filter 't:Amount > $min' --var min:decimal=900 --to csv
                """.formatted(HelpText.RECORDS + HelpText.PIPELINE, HelpText.CSV_XML, HelpText.INPUT + HelpText.OUTPUT, HelpText.LIMITS);
    }

    @Override
    public void options(Args.Spec s) {
        Io.inputOptions(s);
        Io.outputOptions(s);
        Io.limitOptions(s);
        Records.namespaceOptions(s);
        Records.variableOptions(s);
        Records.recordOptions(s);
        Records.csvOptions(s);
        Records.xmlOptions(s);
        PipelineRun.pipelineOptions(s);
        s.value("--to").value("--xslt").value("--provider").repeated("--param").value("--stylesheet-root");
    }

    @Override
    public int run(Args.Parsed p, Context ctx) throws CliException {
        if (p.has("--xslt") || p.has("--provider")) {
            return xslt(p, ctx);
        }
        String to = Args.choice("--to", p.get("--to", "ndjson"), "ndjson", "json", "csv", "xml");
        Namespaces ns = Records.namespaces(p);
        Records.Vars vars = Records.variables(p);
        RecordTransform t = Records.transform(p, ns, vars);
        if (!to.equals("csv")) {
            p.refuse("without --to csv", "--csv-delimiter", "--csv-no-header", "--csv-lf", "--csv-neutralize-formulas");
        }
        if (!to.equals("xml")) {
            p.refuse("without --to xml", "--xml-root", "--xml-record");
        }
        XmlLimits limits = Io.limits(p);
        Io.Output out = Io.output(p);
        TransformPlan plan = Records.compile(t, to, p);
        PipelineOptions o = PipelineRun.options(p, out, limits, vars, ctx);
        Io.Input in = Io.input(p, ctx.stdin);
        ctx.source = in.name;
        return PipelineRun.run(name(), plan, in, out, limits, o, ctx);
    }

    /** EXTENSION POINT: XSLT through a provider bridge (see {@link XsltProviders}). */
    private int xslt(Args.Parsed p, Context ctx) throws CliException {
        if (!p.has("--xslt")) {
            throw CliException.usage("--provider applies to --xslt");
        }
        p.refuse("with --xslt", "--record", "--field", "--required", "--derive", "--constant", "--filter", "--to", "--schema", "--workers",
                "--on-error", "--staging-dir", "--max-staged-bytes"); // provider output has its own bounded staging (--max-output-bytes)
        String provider = Args.choice("--provider", p.get("--provider", "jdk"), "jdk", "saxon");
        Path stylesheet = Io.path("--xslt", p.get("--xslt"));
        if (!Files.isRegularFile(stylesheet)) {
            throw CliException.of(new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read stylesheet " + p.get("--xslt") + ": no such file",
                    XmlLocation.UNKNOWN));
        }
        XsltProviders.XsltRunner runner = ctx.xslt.find(provider).orElseThrow(() -> CliException.unavailable("PROVIDER_UNAVAILABLE",
                "XSLT provider module not available: --provider " + provider + " needs " + XsltProviders.MODULES.get(provider)
                        + ", which is not installed in this build; use a native record transform (--record/--field) instead"));
        XmlLimits limits = Io.limits(p);
        Io.Output out = Io.output(p);
        Io.Input in = Io.input(p, ctx.stdin);
        ctx.source = in.name;
        ctx.xsltParams = p.all("--param");
        ctx.stylesheetRoot = p.has("--stylesheet-root") ? Io.path("--stylesheet-root", p.get("--stylesheet-root")) : null;
        return runner.run(stylesheet, in, out, limits, ctx);
    }
}
