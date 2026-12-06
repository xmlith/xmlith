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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class ArgsTest {
    private static Args.Spec spec() {
        return new Args.Spec().flag("--overwrite").value("--input", "-i").repeated("--field").repeated("--required").value("--max");
    }

    @Test
    void valuesFlagsAliasesAndEqualsForm() throws Exception {
        Args.Parsed p = Args.parse(List.of("-i", "a.xml", "--overwrite", "--max=10", "--field", "x=y"), spec(), "t");
        assertEquals("a.xml", p.get("--input"));
        assertTrue(p.has("--overwrite"));
        assertEquals("10", p.get("--max"));
        assertEquals(List.of("x=y"), p.all("--field"));
    }

    @Test
    void repeatedOptionsKeepCommandLineOrderAcrossNames() throws Exception {
        Args.Parsed p = Args.parse(List.of("--field", "a=1", "--required", "b=2", "--field", "c=3"), spec(), "t");
        List<Args.Occurrence> o = p.inOrder("--field", "--required");
        assertEquals(List.of("a=1", "b=2", "c=3"), o.stream().map(Args.Occurrence::value).toList());
        assertEquals("--required", o.get(1).name());
    }

    @Test
    void dashIsAPositionalAndDoubleDashEndsOptions() throws Exception {
        Args.Parsed p = Args.parse(List.of("-", "--", "--overwrite"), spec(), "t");
        assertEquals(List.of("-", "--overwrite"), p.positionals());
        assertFalse(p.has("--overwrite"));
    }

    @Test
    void usageErrorsNameTheOptionButNeverEchoTheValue() {
        CliException e = assertThrows(CliException.class, () -> Args.parse(List.of("--password=hunter2"), spec(), "t"));
        assertEquals(ExitCodes.USAGE, e.exit());
        assertTrue(e.getMessage().contains("--password"));
        assertFalse(e.getMessage().contains("hunter2"));
        assertThrows(CliException.class, () -> Args.parse(List.of("--input"), spec(), "t"), "missing value");
        assertThrows(CliException.class, () -> Args.parse(List.of("--input", "a", "--input", "b"), spec(), "t"), "single-valued twice");
        assertThrows(CliException.class, () -> Args.parse(List.of("--overwrite=yes"), spec(), "t"), "flag with value");
    }

    @Test
    void sizes() throws Exception {
        assertEquals(64, Args.size("--x", "64"));
        assertEquals(64L << 10, Args.size("--x", "64K"));
        assertEquals(64L << 10, Args.size("--x", "64KiB"));
        assertEquals(64L << 10, Args.size("--x", "64kb"));
        assertEquals(2L << 20, Args.size("--x", "2M"));
        assertEquals(3L << 30, Args.size("--x", "3g"));
        assertEquals(1L << 40, Args.size("--x", "1T"));
        assertEquals(7, Args.size("--x", "7B"));
        for (String bad : new String[] {"", "-1", "1.5M", "M", "12X", "99999999999999999999", "9000000000T"}) {
            CliException e = assertThrows(CliException.class, () -> Args.size("--x", bad), bad);
            assertEquals(ExitCodes.USAGE, e.exit());
        }
    }

    @Test
    void choicesAreCaseInsensitive() throws Exception {
        assertEquals("json", Args.choice("--to", "JSON", "text", "json"));
        assertThrows(CliException.class, () -> Args.choice("--to", "yaml", "text", "json"));
    }
}
