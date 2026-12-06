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
package io.github.xmlith.validate.internal;

import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.validate.ValidationCode;
import io.github.xmlith.validate.ValidationError;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationPolicy;

/** Bounded error recording with redaction limits. */
public final class ErrorSink {
    private final ValidationOptions options;
    private final List<ValidationError> errors = new ArrayList<>();
    private boolean limitReached;
    private long total;

    public ErrorSink(ValidationOptions options) {
        this.options = options;
    }

    /**
     * Records an error. Returns true if validation may continue: FAIL_FAST never continues; COLLECT_BOUNDED continues
     * while at most maxErrors were recorded (the next error sets {@link #limitReached()}); RECORD_QUARANTINE always
     * continues (recording stops at maxErrors; the caller enforces the quarantine bound).
     */
    public boolean add(ValidationCode code, long ordinal, String path, XmlLocation loc, String constraint, String diagnostic) {
        total++;
        ValidationPolicy p = options.policy();
        if (errors.size() >= options.maxErrors()) {
            limitReached = true;
            return p == ValidationPolicy.RECORD_QUARANTINE;
        }
        errors.add(new ValidationError(code, ordinal, path, loc, clip(constraint, 256), clip(diagnostic, options.maxDiagnosticLength())));
        return p != ValidationPolicy.FAIL_FAST;
    }

    static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    /** Forgets the recorded errors (parallel worker sinks are per record). */
    public void clear() {
        errors.clear();
        limitReached = false;
        total = 0;
    }

    public List<ValidationError> errors() {
        return errors;
    }

    public boolean limitReached() {
        return limitReached;
    }

    public long total() {
        return total;
    }

    public ValidationOptions options() {
        return options;
    }

    /**
     * Provider message reduced: the constraint id (text before the first ':' when it looks like
     * {@code cvc-...}) and the message with quoted fragments replaced by an ellipsis.
     */
    public static String[] redactProvider(String message) {
        String m = message == null ? "" : message;
        String id = "";
        int colon = m.indexOf(':');
        if (colon > 0 && colon < 64) {
            String head = m.substring(0, colon).trim();
            boolean ok = !head.isEmpty();
            for (int i = 0; i < head.length() && ok; i++) {
                char c = head.charAt(i);
                ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_';
            }
            if (ok) {
                id = head;
                m = m.substring(colon + 1).trim();
            }
        }
        StringBuilder b = new StringBuilder(Math.min(m.length(), 512));
        boolean in = false;
        for (int i = 0; i < m.length(); i++) {
            char c = m.charAt(i);
            if (c == '\'' || c == '"') {
                if (!in) {
                    b.append(c).append('…');
                }
                if (in) {
                    b.append(c);
                }
                in = !in;
            } else if (!in) {
                b.append(c);
            }
        }
        return new String[] {id.isEmpty() ? "provider" : id, b.toString()};
    }
}
