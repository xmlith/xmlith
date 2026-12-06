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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import io.github.xmlith.XmlException;
import io.github.xmlith.core.XmlEngine;

/**
 * The {@code xmlith} dispatcher, usable in-process (tests) and from {@link Main}. Data goes to {@code stdout} only;
 * diagnostics go to {@code stderr} only.
 */
final class Cli {
    private final Map<String, Command> commands = new LinkedHashMap<>();
    private final TypedAdapters adapters;
    private final XsltProviders xslt;

    Cli() {
        this(TypedAdapters.standard(), XsltProviders.standard());
    }

    Cli(TypedAdapters adapters, XsltProviders xslt) {
        this.adapters = adapters;
        this.xslt = xslt;
        for (Command c : List.of(new ValidateCommand(), new SelectCommand(), new TransformCommand(), new ConvertCommand(),
                new InspectCommand(), new ExplainCommand())) {
            commands.put(c.name(), c);
        }
    }

    /** Runs {@code xmlith args}; returns the exit code. Never throws. */
    int run(String[] argv, InputStream stdin, OutputStream stdout, OutputStream stderr, Cancellation cancel) {
        List<String> args = Arrays.asList(argv);
        Diagnostics.Format format = preScanFormat(args);
        // global options before the command
        int i = 0;
        boolean help = false;
        boolean version = false;
        while (i < args.size() && args.get(i).startsWith("-") && !args.get(i).equals("-")) {
            String t = args.get(i);
            if (t.equals("--help") || t.equals("-h")) {
                help = true;
            } else if (t.equals("--version") || t.equals("-V")) {
                version = true;
            } else if (t.equals("--format")) {
                i++;
            } else if (!t.startsWith("--format=") && !t.equals("--verbose")) {
                return usage(stderr, format, null, "unknown global option " + optionName(t) + " (see xmlith --help)");
            }
            i++;
        }
        if (format == null) {
            return usage(stderr, Diagnostics.Format.HUMAN, null, "--format: expected one of human|json");
        }
        if (i >= args.size()) {
            if (version) {
                return write(stdout, versionText());
            }
            if (help) {
                return write(stdout, globalHelp());
            }
            write(stderr, globalHelp());
            return ExitCodes.USAGE;
        }
        String name = args.get(i);
        List<String> rest = new ArrayList<>(args.subList(0, i));
        rest.addAll(args.subList(i + 1, args.size()));
        if (name.equals("help")) {
            if (i + 1 >= args.size()) {
                return write(stdout, globalHelp());
            }
            Command c = commands.get(args.get(i + 1));
            if (c == null) {
                return usage(stderr, format, null, "unknown command '" + args.get(i + 1) + "' (commands: " + String.join(", ", commands.keySet()) + ")");
            }
            return write(stdout, c.help());
        }
        if (name.equals("version")) {
            return write(stdout, versionText());
        }
        Command cmd = commands.get(name);
        if (cmd == null) {
            return usage(stderr, format, null, "unknown command '" + name + "' (commands: " + String.join(", ", commands.keySet()) + ")");
        }
        int end = rest.indexOf("--");
        List<String> optionPart = end < 0 ? rest : rest.subList(0, end);
        if (help || optionPart.contains("--help") || optionPart.contains("-h")) {
            return write(stdout, cmd.help());
        }
        Args.Spec spec = new Args.Spec();
        cmd.options(spec);
        spec.flag("--help", "-h").value("--format").flag("--verbose");
        Args.Parsed parsed;
        try {
            parsed = Args.parse(rest, spec, name);
        } catch (CliException e) {
            new Diagnostics(stderr, format, name, false).failure(e, null);
            return e.exit();
        }
        if (parsed.has("--help")) {
            return write(stdout, cmd.help());
        }
        Diagnostics diag = new Diagnostics(stderr, format, name, parsed.has("--verbose"));
        Context ctx = new Context(stdin, stdout, diag, cancel, adapters, xslt);
        int exit;
        try {
            if (!parsed.positionals().isEmpty()) {
                throw CliException.usage("unexpected argument '" + Diagnostics.redact(parsed.positionals().get(0))
                        + "' (inputs and outputs are given with --input/--output)");
            }
            exit = cmd.run(parsed, ctx);
            flush(stdout);
        } catch (CliException e) {
            exit = report(diag, ctx, cancel, e);
        } catch (XmlException e) {
            exit = report(diag, ctx, cancel, CliException.of(e));
        } catch (OutOfMemoryError e) {
            exit = report(diag, ctx, cancel, CliException.internal("out of memory: lower the input or limits, or raise the JVM heap"
                    + " (JAVA_OPTS=-Xmx…)", null));
        } catch (RuntimeException | Error e) {
            if (Boolean.getBoolean("xmlith.debug")) {
                e.printStackTrace(new java.io.PrintStream(stderr, true, StandardCharsets.UTF_8));
            }
            exit = report(diag, ctx, cancel, CliException.internal("internal error: " + e.getClass().getName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()), e));
        }
        return exit;
    }

    private static int report(Diagnostics diag, Context ctx, Cancellation cancel, CliException e) {
        if (cancel.cancelled() && e.exit() != ExitCodes.USAGE) {
            e = CliException.of(Cancellation.cancelledException());
        }
        diag.failure(e, ctx.source);
        diag.result("FAILED", e.exit(), new Json().put("code", e.code()), "failed (exit " + e.exit() + ")", false);
        return e.exit();
    }

    private static void flush(OutputStream out) throws CliException {
        try {
            out.flush();
        } catch (IOException e) {
            throw CliException.io("cannot write standard output: " + e.getMessage(), e);
        }
    }

    private static Diagnostics.Format preScanFormat(List<String> args) {
        String v = "human";
        for (int i = 0; i < args.size(); i++) {
            String t = args.get(i);
            if (t.equals("--")) {
                break;
            }
            if (t.equals("--format") && i + 1 < args.size()) {
                v = args.get(i + 1);
            } else if (t.startsWith("--format=")) {
                v = t.substring("--format=".length());
            }
        }
        return switch (v.toLowerCase(java.util.Locale.ROOT)) {
            case "human", "text" -> Diagnostics.Format.HUMAN;
            case "json" -> Diagnostics.Format.JSON;
            default -> null;
        };
    }

    private static String optionName(String t) {
        int eq = t.indexOf('=');
        return eq > 0 ? t.substring(0, eq) : t;
    }

    private static int usage(OutputStream stderr, Diagnostics.Format f, String command, String message) {
        new Diagnostics(stderr, f, command, false).failure(CliException.usage(message), null);
        return ExitCodes.USAGE;
    }

    private static int write(OutputStream out, String text) {
        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            return ExitCodes.OK;
        } catch (IOException e) {
            return ExitCodes.IO;
        }
    }


    static String version() {
        Properties p = new Properties();
        try (InputStream in = Cli.class.getResourceAsStream("version.properties")) {
            if (in != null) {
                p.load(in);
            }
        } catch (IOException ignored) {
            // fall through to "unknown"
        }
        return p.getProperty("version", "unknown");
    }

    static String versionText() {
        return "xmlith " + version() + "\n"
                + "engine profile " + XmlEngine.PROFILE + "; Java " + System.getProperty("java.version") + " ("
                + System.getProperty("java.vendor") + ")\n";
    }

    String globalHelp() {
        StringBuilder b = new StringBuilder();
        b.append("""
                xmlith — secure, bounded XML processing from the command line (Xmlith %s)

                Usage:
                  xmlith <command> [options]
                  xmlith <command> --help
                  xmlith --version

                Commands:
                """.formatted(version()));
        for (Command c : commands.values()) {
            b.append("  ").append(String.format("%-10s", c.name())).append(c.summary()).append('\n');
        }
        b.append("""

                Global options:
                  -h, --help             show help (global, or for a command)
                  -V, --version          show the version
                  --format human|json    diagnostics format on standard error (default human; json = one object per line)
                  --verbose              also print a result summary on success (human format)

                Data goes to standard output (or --output); diagnostics go to standard error only.

                Exit codes:
                  0 OK, 1 INVALID input, 2 USAGE error, 3 IO error, 4 LIMIT exceeded, 5 INTERNAL error,
                  6 UNAVAILABLE optional module/provider, 130 CANCELLED

                Documentation: docs/cli.md
                """);
        return b.toString();
    }
}
