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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

class DiagnosticsTest {
    @Test
    void credentialsAreRedacted() {
        String[] secrets = {
            "connect jdbc:postgresql://db.example:5432/app?user=etl&password=s3cr3t failed",
            "login failed: password=s3cr3t; user=etl",
            "GET https://etl:s3cr3t@host.example/path",
            "token: s3cr3t",
            "jdbc:oracle:thin:etl/s3cr3t@//db:1521/XE",
            "Authorization=s3cr3t",
        };
        for (String s : secrets) {
            String r = Diagnostics.redact(s);
            assertFalse(r.contains("s3cr3t"), r);
            assertTrue(r.contains("<redacted>"), r);
        }
        assertEquals("plain message at line 3", Diagnostics.redact("plain message at line 3"));
    }

    @Test
    void failureLinesAreRedactedInBothFormats() {
        CliException e = CliException.of(new XmlException(XmlErrorCode.SINK_IO_ERROR,
                "cannot connect jdbc:postgresql://h/db?password=s3cr3t", XmlLocation.UNKNOWN));
        for (Diagnostics.Format f : Diagnostics.Format.values()) {
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            new Diagnostics(err, f, "convert", false).failure(e, "in.xml");
            String s = err.toString(StandardCharsets.UTF_8);
            assertFalse(s.contains("s3cr3t"), s);
            assertTrue(s.endsWith("\n"));
        }
    }

    @Test
    void rawMessageDropsCodePrefixAndLocationSuffix() {
        XmlException e = new XmlException(XmlErrorCode.MISMATCHED_END_TAG, "end tag </b> does not match <a>", new XmlLocation(10, 2, 5));
        assertTrue(e.getMessage().startsWith("MALFORMED_XML/MISMATCHED_END_TAG: "));
        assertEquals("end tag </b> does not match <a>", Diagnostics.rawMessage(e));
    }

    @Test
    void jsonLinesAreValidAndLocated() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        XmlException x = new XmlException(XmlErrorCode.MISMATCHED_END_TAG, "bad \"tag\"\nwith newline ", new XmlLocation(10, 2, 5));
        new Diagnostics(err, Diagnostics.Format.JSON, "select", false).failure(CliException.of(x), "in.xml");
        String line = err.toString(StandardCharsets.UTF_8);
        assertEquals(1, line.split("\n").length, "one line: " + line);
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) CliTestSupport.MiniJson.parse(line.trim());
        assertEquals("error", m.get("type"));
        assertEquals("select", m.get("command"));
        assertEquals("MISMATCHED_END_TAG", m.get("code"));
        assertEquals("MALFORMED_XML", m.get("category"));
        assertEquals(1L, m.get("exit"));
        assertEquals("INVALID", m.get("exitName"));
        assertEquals(2L, m.get("line"));
        assertEquals(5L, m.get("column"));
        assertEquals(10L, m.get("offset"));
        assertEquals("in.xml", m.get("source"));
        assertEquals("bad \"tag\"\nwith newline ", m.get("message"));
    }

    @Test
    void jsonQuotingEscapesControlsAndLoneSurrogates() {
        assertEquals("\"a\\u0001b\\u007f\\ud800c\"", Json.quote("a\u0001b\u007f\ud800c"));
        assertEquals("\"😀\"", Json.quote("😀"), "a valid pair stays literal");
    }
}
