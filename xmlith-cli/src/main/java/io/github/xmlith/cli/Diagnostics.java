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
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.validate.SchemaDiagnostic;
import io.github.xmlith.validate.ValidationError;

/**
 * The single writer of diagnostics (standard error). Human format: one readable line per diagnostic. JSON format: one
 * JSON object per line (NDJSON), with a {@code type} field: {@code error}, {@code validation-error},
 * {@code schema-diagnostic}, {@code note} or {@code result}. Every message passes {@link #redact} (credentials never reach
 * diagnostics), stack traces are never printed, and lines end with {@code \n} in UTF-8 on every platform.
 */
final class Diagnostics {
    enum Format { HUMAN, JSON }

    private final OutputStream err;
    private final Format format;
    private final String command;
    private final boolean verbose;

    Diagnostics(OutputStream err, Format format, String command, boolean verbose) {
        this.err = err;
        this.format = format;
        this.command = command;
        this.verbose = verbose;
    }

    Format format() {
        return format;
    }

    boolean json() {
        return format == Format.JSON;
    }

    boolean verbose() {
        return verbose;
    }


    /** The terminal failure of a command. */
    void failure(CliException e, String source) {
        XmlException x = e.xml();
        String message = redact(e.getMessage() == null ? "" : e.getMessage());
        if (json()) {
            Json j = base("error").put("exit", e.exit()).put("exitName", ExitCodes.name(e.exit())).put("code", e.code())
                    .put("category", e.category()).put("message", message)
                    .put("source", source == null ? null : redact(source));
            location(j, x == null ? XmlLocation.UNKNOWN : x.location());
            if (x != null && x.limit() >= 0) {
                j.put("limit", x.limit());
            }
            line(j.toString());
            return;
        }
        StringBuilder b = new StringBuilder("xmlith");
        if (command != null) {
            b.append(' ').append(command);
        }
        if (e.exit() == ExitCodes.USAGE && x == null) {
            b.append(": usage error: ").append(message);
            line(b.toString());
            line("Try 'xmlith " + (command == null ? "" : command + " ") + "--help'.");
            return;
        }
        b.append(": error: ").append(e.code());
        if (x != null) {
            b.append(" (").append(x.category()).append(')');
        }
        String where = where(source, x == null ? XmlLocation.UNKNOWN : x.location());
        if (!where.isEmpty()) {
            b.append(" at ").append(where);
        }
        b.append(": ").append(message);
        if (x != null && x.limit() >= 0) {
            b.append(" (limit ").append(x.limit()).append(')');
        }
        line(b.toString());
    }

    void validationError(ValidationError ve, String source) {
        String msg = redact(ve.diagnostic() == null ? "" : ve.diagnostic());
        if (json()) {
            Json j = base("validation-error").put("source", source == null ? null : redact(source)).put("code", ve.code().name());
            if (ve.recordOrdinal() > 0) {
                j.put("record", ve.recordOrdinal());
            }
            j.put("path", ve.path());
            location(j, ve.location());
            j.put("constraint", redact(ve.constraint() == null ? "" : ve.constraint())).put("message", msg);
            line(j.toString());
            return;
        }
        StringBuilder b = new StringBuilder();
        String where = where(source, ve.location());
        b.append(where.isEmpty() ? "?" : where).append(": invalid: ").append(ve.code());
        if (ve.recordOrdinal() > 0) {
            b.append(" record ").append(ve.recordOrdinal());
        }
        if (ve.path() != null && !ve.path().isEmpty()) {
            b.append(" at ").append(ve.path());
        }
        if (ve.constraint() != null && !ve.constraint().isEmpty()) {
            b.append(" [").append(redact(ve.constraint())).append(']');
        }
        if (!msg.isEmpty()) {
            b.append(": ").append(msg);
        }
        line(b.toString());
    }

    void schemaDiagnostic(SchemaDiagnostic d) {
        if (json()) {
            line(base("schema-diagnostic").put("code", d.code().name()).put("document", redact(d.document())).put("line", d.line())
                    .put("column", d.column()).put("component", d.component()).put("message", redact(d.message())).toString());
            return;
        }
        line("schema " + redact(d.document()) + ":" + d.line() + ":" + d.column() + ": " + d.code()
                + (d.component().isEmpty() ? "" : " [" + d.component() + "]") + ": " + redact(d.message()));
    }

    /** Informational line: always in JSON format, only with --verbose in human format. */
    void note(String human, Json fields) {
        if (json()) {
            line(base("note").put("message", redact(human)).merge(fields).toString());
        } else if (verbose) {
            line("xmlith " + command + ": " + redact(human));
        }
    }

    /**
     * Final result line. JSON: always. Human: when {@code always} (validate) or with --verbose.
     */
    void result(String status, int exit, Json fields, String human, boolean always) {
        if (json()) {
            line(base("result").put("status", status).put("exit", exit).put("exitName", ExitCodes.name(exit)).merge(fields).toString());
        } else if (always || verbose) {
            line("xmlith " + command + ": " + redact(human));
        }
    }

    /** Free-form human line (help errors, warnings); JSON mode wraps it as a note. */
    void warning(String message) {
        if (json()) {
            line(base("warning").put("message", redact(message)).toString());
        } else {
            line("xmlith" + (command == null ? "" : " " + command) + ": warning: " + redact(message));
        }
    }

    private Json base(String type) {
        Json j = new Json().put("type", type);
        if (command != null) {
            j.put("command", command);
        }
        return j;
    }

    private static void location(Json j, XmlLocation l) {
        if (l != null && l.line() >= 0) {
            j.put("line", l.line()).put("column", l.column());
        }
        if (l != null && l.byteOffset() >= 0) {
            j.put("offset", l.byteOffset());
        }
    }

    private static String where(String source, XmlLocation l) {
        StringBuilder b = new StringBuilder();
        if (source != null) {
            b.append(redact(source));
        }
        if (l != null && l.line() >= 0) {
            b.append(':').append(l.line()).append(':').append(l.column());
        }
        if (l != null && l.byteOffset() >= 0) {
            b.append(" (offset ").append(l.byteOffset()).append(')');
        }
        return b.toString();
    }

    private void line(String s) {
        try {
            err.write((s + "\n").getBytes(StandardCharsets.UTF_8));
            err.flush();
        } catch (IOException ignored) {
            // standard error is gone: nothing else can report it
        }
    }


    /**
     * The library message without the {@code CATEGORY/CODE: } prefix and the {@code [offset ...]} suffix that
     * {@link XmlException#getMessage()} adds (both are reported as separate fields).
     */
    static String rawMessage(XmlException e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        String prefix = e.category() + "/" + e.code();
        if (m.startsWith(prefix)) {
            m = m.substring(prefix.length());
            if (m.startsWith(": ")) {
                m = m.substring(2);
            }
        }
        if (e.location() != null && e.location().byteOffset() >= 0) {
            String suffix = " " + e.location();
            if (m.endsWith(suffix)) {
                m = m.substring(0, m.length() - suffix.length());
            }
        }
        return m;
    }

    private static final Pattern JDBC = Pattern.compile("jdbc:[^\\s\"'<>]+");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|credentials?|authorization)(\\s*[=:]\\s*)[^\\s&;,\"'<>]+");
    private static final Pattern URL_USERINFO = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)[^/@\\s:\"']+:[^/@\\s\"']+@");

    /**
     * Removes credentials from a diagnostic: JDBC URLs (whole), {@code password=...}-style key/value secrets and
     * {@code user:password@} URL user info.
     */
    static String redact(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        String r = JDBC.matcher(s).replaceAll("jdbc:<redacted>");
        r = SECRET.matcher(r).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + m.group(2) + "<redacted>"));
        r = URL_USERINFO.matcher(r).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + "<redacted>@"));
        return r;
    }
}
