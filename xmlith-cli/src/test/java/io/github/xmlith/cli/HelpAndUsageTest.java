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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.cli.CliTestSupport.run;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class HelpAndUsageTest {
    static final List<String> COMMANDS = List.of("validate", "select", "transform", "convert", "inspect", "explain");

    @Test
    void versionGoesToStdout() {
        for (String v : new String[] {"--version", "-V", "version"}) {
            CliTestSupport.Result r = run(v).expect(0);
            assertTrue(r.out().startsWith("xmlith " + Cli.version() + "\n"), r.out());
            assertFalse(Cli.version().contains("${"), "version resource is filtered");
            assertTrue(r.out().contains("SECURE_XML10"));
            assertEquals("", r.err());
        }
    }

    @Test
    void globalHelpListsEveryCommandAndTheExitCodes() {
        for (String h : new String[] {"--help", "-h", "help"}) {
            CliTestSupport.Result r = run(h).expect(0);
            for (String c : COMMANDS) {
                assertTrue(r.out().contains("  " + c), c);
            }
            assertTrue(r.out().contains("130 CANCELLED"));
            assertEquals("", r.err());
        }
    }

    @Test
    void noArgumentsIsAUsageErrorWithHelpOnStderr() {
        CliTestSupport.Result r = run().expect(2);
        assertEquals("", r.out());
        assertTrue(r.err().contains("Commands:"));
    }

    @Test
    void perCommandHelpInEveryForm() {
        for (String c : COMMANDS) {
            for (String[] argv : new String[][] {{c, "--help"}, {c, "-h"}, {"help", c}, {"--help", c}, {c, "--input", "x", "--help"}}) {
                CliTestSupport.Result r = run(argv).expect(0);
                assertTrue(r.out().startsWith("Usage: xmlith " + c), String.join(" ", argv) + ": " + r.out());
                assertEquals("", r.err());
            }
        }
    }

    /** Every option a command's help mentions is accepted by that command (help and parser never drift apart). */
    @Test
    void helpMentionsOnlyAcceptedOptions() {
        java.util.regex.Pattern opt = java.util.regex.Pattern.compile("(?<![\\w-])--[a-z][a-z-]*");
        for (Command c : List.of(new ValidateCommand(), new SelectCommand(), new TransformCommand(), new ConvertCommand(), new InspectCommand(),
                new ExplainCommand())) {
            Args.Spec spec = new Args.Spec();
            c.options(spec);
            java.util.regex.Matcher m = opt.matcher(c.help());
            while (m.find()) {
                String o = m.group();
                assertTrue(spec.knows(o) || List.of("--help", "--format", "--verbose", "--version").contains(o),
                        c.name() + " help mentions " + o + " which it does not accept");
            }
        }
    }

    @Test
    void unknownCommandAndOptionAreUsageErrors() {
        CliTestSupport.Result r = run("frobnicate").expect(2);
        assertTrue(r.err().contains("unknown command 'frobnicate'"));
        r = run("select", "--bogus", "1").expect(2);
        assertTrue(r.err().contains("unknown option --bogus"));
        assertTrue(r.err().contains("Try 'xmlith select --help'"));
        assertEquals("", r.out());
        r = run("help", "nope").expect(2);
        run("--bogus").expect(2);
        run("--format", "yaml", "inspect").expect(2);
    }

    @Test
    void missingRequiredOptionsAreUsageErrors() {
        assertTrue(run("inspect").expect(2).err().contains("--input is required"));
        assertTrue(run("select", "--input", "x.xml").expect(2).err().contains("--query is required"));
        assertTrue(run("validate", "--input", "x.xml").expect(2).err().contains("--schema is required"));
        assertTrue(run("transform", "--input", "x.xml").expect(2).err().contains("--record is required"));
        assertTrue(run("explain").expect(2).err().contains("either --query"));
        assertTrue(run("inspect", "stray.xml").expect(2).err().contains("unexpected argument"));
    }

    @Test
    void usageErrorsAsJson() {
        for (String[] argv : new String[][] {{"--format", "json", "select", "--bogus"}, {"select", "--format=json", "--input", "x.xml"}}) {
            CliTestSupport.Result r = run(argv).expect(2);
            Map<String, Object> e = r.jsonOfType("error");
            assertEquals("USAGE", e.get("code"));
            assertEquals(2L, e.get("exit"));
            assertEquals("select", e.get("command"));
        }
    }
}
