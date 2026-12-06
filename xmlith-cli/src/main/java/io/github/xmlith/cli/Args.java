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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Hand-rolled command-line parsing (no dependency). Options are {@code --name value} or {@code --name=value}; flags take
 * no value; repeatable options keep every occurrence in command-line order (relative order across options is kept too,
 * so {@code --field} and {@code --required} interleave as written). {@code --} ends option parsing. Option values are
 * never echoed in errors (they may hold credentials): errors name the option only.
 */
final class Args {
    private Args() {
    }

    /** How an option takes values. */
    enum Kind { FLAG, VALUE, REPEATED }

    /** Declared options of one command. */
    static final class Spec {
        private final Map<String, Kind> kinds = new LinkedHashMap<>();
        private final Map<String, String> aliases = new LinkedHashMap<>();

        Spec flag(String name, String... alias) {
            return add(name, Kind.FLAG, alias);
        }

        Spec value(String name, String... alias) {
            return add(name, Kind.VALUE, alias);
        }

        Spec repeated(String name, String... alias) {
            return add(name, Kind.REPEATED, alias);
        }

        private Spec add(String name, Kind k, String... alias) {
            if (kinds.put(name, k) != null) {
                throw new IllegalStateException("duplicate option " + name);
            }
            for (String a : alias) {
                aliases.put(a, name);
            }
            return this;
        }

        boolean knows(String name) {
            return kinds.containsKey(name);
        }

        Kind kind(String name) {
            return kinds.get(name);
        }

        String canonical(String token) {
            return aliases.getOrDefault(token, token);
        }
    }

    /** One occurrence of an option, in command-line order. */
    record Occurrence(String name, String value) {
    }

    /** Parse result. */
    static final class Parsed {
        private final List<Occurrence> occurrences = new ArrayList<>();
        private final List<String> positionals = new ArrayList<>();

        boolean has(String name) {
            for (Occurrence o : occurrences) {
                if (o.name().equals(name)) {
                    return true;
                }
            }
            return false;
        }

        /** The value of a single-valued option, or null. */
        String get(String name) {
            for (Occurrence o : occurrences) {
                if (o.name().equals(name)) {
                    return o.value();
                }
            }
            return null;
        }

        String get(String name, String dflt) {
            String v = get(name);
            return v == null ? dflt : v;
        }

        String require(String name, String what) throws CliException {
            String v = get(name);
            if (v == null) {
                throw CliException.usage(name + " is required (" + what + ")");
            }
            return v;
        }

        List<String> all(String name) {
            List<String> out = new ArrayList<>();
            for (Occurrence o : occurrences) {
                if (o.name().equals(name)) {
                    out.add(o.value());
                }
            }
            return out;
        }

        /** Occurrences of any of {@code names}, in command-line order. */
        List<Occurrence> inOrder(String... names) {
            List<Occurrence> out = new ArrayList<>();
            for (Occurrence o : occurrences) {
                for (String n : names) {
                    if (o.name().equals(n)) {
                        out.add(o);
                        break;
                    }
                }
            }
            return out;
        }

        List<String> positionals() {
            return positionals;
        }

        /** Refuses options of {@code names} that are present (they do not apply in the current mode). */
        void refuse(String why, String... names) throws CliException {
            for (String n : names) {
                if (has(n)) {
                    throw CliException.usage(n + " cannot be used " + why);
                }
            }
        }
    }

    static Parsed parse(List<String> argv, Spec spec, String command) throws CliException {
        Parsed p = new Parsed();
        boolean optionsEnded = false;
        for (int i = 0; i < argv.size(); i++) {
            String t = argv.get(i);
            if (optionsEnded || !t.startsWith("-") || t.equals("-")) {
                p.positionals.add(t);
                continue;
            }
            if (t.equals("--")) {
                optionsEnded = true;
                continue;
            }
            String name = t;
            String value = null;
            int eq = t.indexOf('=');
            if (t.startsWith("--") && eq > 2) {
                name = t.substring(0, eq);
                value = t.substring(eq + 1);
            }
            name = spec.canonical(name);
            Kind k = spec.kind(name);
            if (k == null) {
                throw CliException.usage("unknown option " + name + " for '" + command + "' (see xmlith " + command + " --help)");
            }
            if (k == Kind.FLAG) {
                if (value != null) {
                    throw CliException.usage(name + " takes no value");
                }
                p.occurrences.add(new Occurrence(name, "true"));
                continue;
            }
            if (value == null) {
                if (i + 1 >= argv.size()) {
                    throw CliException.usage(name + " needs a value");
                }
                value = argv.get(++i);
            }
            if (k == Kind.VALUE && p.has(name)) {
                throw CliException.usage(name + " given more than once");
            }
            p.occurrences.add(new Occurrence(name, value));
        }
        return p;
    }


    /** Non-negative size in bytes; optional binary suffix K, M, G or T (also KiB/KB...; 1K = 1024). */
    static long size(String option, String v) throws CliException {
        Objects.requireNonNull(v);
        String s = v.trim().toUpperCase(Locale.ROOT);
        long mult = 1;
        if (s.endsWith("IB")) {
            s = s.substring(0, s.length() - 2);
        } else if (s.endsWith("B")) {
            s = s.substring(0, s.length() - 1);
        }
        if (!s.isEmpty()) {
            char c = s.charAt(s.length() - 1);
            int shift = switch (c) {
                case 'K' -> 10;
                case 'M' -> 20;
                case 'G' -> 30;
                case 'T' -> 40;
                default -> 0;
            };
            if (shift > 0) {
                mult = 1L << shift;
                s = s.substring(0, s.length() - 1);
            }
        }
        long n = number(option, s, Long.MAX_VALUE);
        if (n > Long.MAX_VALUE / mult) {
            throw CliException.usage(option + ": size too large");
        }
        return n * mult;
    }

    /** Non-negative integer <= {@code max}. */
    static long number(String option, String v, long max) throws CliException {
        String s = v.trim();
        if (s.isEmpty() || s.length() > 19) {
            throw CliException.usage(option + ": expected a non-negative number");
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                throw CliException.usage(option + ": expected a non-negative number");
            }
        }
        long n;
        try {
            n = Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw CliException.usage(option + ": number too large");
        }
        if (n > max) {
            throw CliException.usage(option + ": at most " + max);
        }
        return n;
    }

    static int intValue(String option, String v) throws CliException {
        return (int) number(option, v, Integer.MAX_VALUE);
    }

    /** One of {@code choices} (case-insensitive), returned in lower case. */
    static String choice(String option, String v, String... choices) throws CliException {
        String s = v.toLowerCase(Locale.ROOT);
        for (String c : choices) {
            if (c.equals(s)) {
                return c;
            }
        }
        throw CliException.usage(option + ": expected one of " + String.join("|", choices));
    }
}
