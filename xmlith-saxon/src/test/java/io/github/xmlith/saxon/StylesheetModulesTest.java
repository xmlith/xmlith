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
package io.github.xmlith.saxon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.JdkProvider;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XmlProvider;

/** The approved offline stylesheet-module policy on both provider routes, and everything it must still deny. */
class StylesheetModulesTest {
    static final String NS = "xmlns:xsl='http://www.w3.org/1999/XSL/Transform'";
    static final List<Function<ProviderPolicy, XmlProvider>> PROVIDERS = List.of(JdkProvider::create, SaxonProvider::create);

    static String main(String importHref, String body) {
        return "<xsl:stylesheet version='1.0' " + NS + "><xsl:import href='" + importHref + "'/><xsl:output method='text'/>"
                + "<xsl:template match='/'>" + body + "</xsl:template></xsl:stylesheet>";
    }

    static String run(XmlProvider p, Path sheet) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        p.compileStylesheet(XmlSource.path(sheet)).transform(p.load(XmlSource.bytes("<r/>".getBytes(StandardCharsets.UTF_8))), Params.none(),
                OutputTarget.stream(out));
        return out.toString(StandardCharsets.UTF_8);
    }

    static ProviderErrorCode code(XmlProvider p, Path sheet) {
        return assertThrows(ProviderException.class, () -> run(p, sheet), p.capabilities().name()).code();
    }

    @Test
    void approvedModulesResolveNestedAndEverythingElseIsDenied(@TempDir Path tmp) throws Exception {
        Path root = Files.createDirectories(tmp.resolve("root"));
        Path lib = Files.createDirectories(root.resolve("lib"));
        // Trust rule: the approved tree must not be group/other-writable, whatever the host's umask
        for (Path d : new Path[] {root, lib}) {
            Files.setPosixFilePermissions(d, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        Files.writeString(lib.resolve("common.xsl"), "<xsl:stylesheet version='1.0' " + NS + "><xsl:include href='parts.xsl'/>"
                + "<xsl:template name='greet'>hello</xsl:template></xsl:stylesheet>");
        Files.writeString(lib.resolve("parts.xsl"), "<xsl:stylesheet version='1.0' " + NS + "><xsl:template name='part'>part</xsl:template>"
                + "</xsl:stylesheet>");
        Files.writeString(outside.resolve("evil.xsl"), "<xsl:stylesheet version='1.0' " + NS + "><xsl:template name='greet'>evil</xsl:template>"
                + "</xsl:stylesheet>");
        Files.createSymbolicLink(lib.resolve("link.xsl"), outside.resolve("evil.xsl"));
        Files.writeString(root.resolve("dtd.xsl"), "<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/hosts'>]><xsl:stylesheet version='1.0' " + NS
                + "><xsl:template name='greet'>&e;</xsl:template></xsl:stylesheet>");
        Files.writeString(root.resolve("big.xsl"), "<xsl:stylesheet version='1.0' " + NS + "><!--" + "x".repeat(5000) + "--></xsl:stylesheet>");
        String call = "<xsl:call-template name='greet'/>|<xsl:call-template name='part'/>";
        Path ok = Files.writeString(root.resolve("main.xsl"), main("lib/common.xsl", call));
        ProviderPolicy approved = ProviderPolicy.builder().stylesheetModules(root).maxStylesheetBytes(4096).build();
        for (Function<ProviderPolicy, XmlProvider> f : PROVIDERS) {
            XmlProvider p = f.apply(approved);
            assertEquals("hello|part", run(p, ok), p.capabilities().name() + ": nested relative import/include inside the root");
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, code(p, Files.writeString(root.resolve("m1.xsl"), main("../outside/evil.xsl",
                    "<xsl:call-template name='greet'/>"))), "escape by ..");
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, code(p, Files.writeString(root.resolve("m2.xsl"), main("lib/link.xsl",
                    "<xsl:call-template name='greet'/>"))), "escape by a symbolic link");
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, code(p, Files.writeString(root.resolve("m3.xsl"), main(outside.resolve("evil.xsl")
                    .toUri().toString(), "<xsl:call-template name='greet'/>"))), "file: URI outside the root");
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, code(p, Files.writeString(root.resolve("m4.xsl"), main("http://127.0.0.1:9/x.xsl",
                    "<xsl:call-template name='greet'/>"))), "network scheme");
            assertEquals(ProviderErrorCode.STYLESHEET_REJECTED, code(p, Files.writeString(root.resolve("m5.xsl"), main("dtd.xsl",
                    "<xsl:call-template name='greet'/>"))), "a module passes the native secure parser (no DTD)");
            assertEquals(ProviderErrorCode.STYLESHEET_LIMIT, code(p, Files.writeString(root.resolve("m6.xsl"), main("big.xsl", ""))),
                    "module size bound");
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, code(p, Files.writeString(root.resolve("m7.xsl"), main("lib/parts.xsl",
                    "<xsl:copy-of select=\"document('lib/parts.xsl')\"/>"))), "document() stays denied with an approved root");
            XmlProvider deny = f.apply(ProviderPolicy.secureDefaults());
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, code(deny, ok), "default policy: every module denied");
        }
    }
}
