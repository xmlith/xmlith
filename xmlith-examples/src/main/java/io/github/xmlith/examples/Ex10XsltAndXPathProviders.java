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
package io.github.xmlith.examples;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.jaxp.CompiledXPath;
import io.github.xmlith.jaxp.JdkProvider;
import io.github.xmlith.jaxp.NodeValue;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.jaxp.XmlProvider;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.saxon.SaxonProvider;
import io.github.xmlith.transform.Transform;

/**
 * Migration: {@code Transformer}/XPath APIs -> explicit provider bridges (standards semantics, materialized provider
 * execution) or native record transforms (streaming). The provider is chosen in code: JDK (XPath 1.0 / XSLT 1.0) or
 * the optional Saxon HE (XPath 3.1 / XSLT 3.0); external access is denied by default; nothing falls back.
 */
public final class Ex10XsltAndXPathProviders {
    static final byte[] XML = "<orders><order id='1'><total>9.50</total></order><order id='2'><total>3.00</total></order></orders>"
            .getBytes(StandardCharsets.UTF_8);
    static final String XSLT1 = "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:output method='text'/>"
            + "<xsl:param name='label'/><xsl:template match='/'><xsl:value-of select='$label'/>:<xsl:for-each select='//order'>"
            + "<xsl:value-of select='@id'/>;</xsl:for-each></xsl:template></xsl:stylesheet>";
    static final String XSLT3 = "<xsl:stylesheet version='3.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:output method='text'/>"
            + "<xsl:template match='/'><xsl:value-of select=\"string-join(//order ! (@id || '=' || total), ',')\"/></xsl:template>"
            + "</xsl:stylesheet>";

    static String xslt(XmlProvider p, String stylesheet, Params params) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        p.compileStylesheet(XmlSource.bytes(stylesheet.getBytes(StandardCharsets.UTF_8))).transform(p.load(XmlSource.bytes(XML)), params,
                OutputTarget.stream(out));
        return out.toString(StandardCharsets.UTF_8);
    }

    public static String run() {
        XmlProvider jdk = JdkProvider.create(ProviderPolicy.secureDefaults());
        XmlProvider saxon = SaxonProvider.create(ProviderPolicy.secureDefaults());
        ProviderDocument doc = jdk.load(XmlSource.bytes(XML)); // parsed by the native secure parser, then materialized
        CompiledXPath sum = jdk.compileXPath("sum(//total[number(.) > $min])", XPathOptions.builder().variable("min", ParamType.NUMBER).build());
        double over = sum.evaluateNumber(doc, Params.none().with("min", 5.0));
        List<String> ids = new ArrayList<>();
        for (NodeValue v : saxon.compileXPath("//order/@id", XPathOptions.none()).evaluateNodes(saxon.load(XmlSource.bytes(XML)), Params.none())) {
            ids.add(v.value());
        }
        String jdkOut = xslt(jdk, XSLT1, Params.none().with("label", "ids"));
        String saxonOut = xslt(saxon, XSLT3, Params.none());
        String jdkOnXslt3;
        try {
            xslt(jdk, XSLT3, Params.none());
            jdkOnXslt3 = "accepted?!";
        } catch (ProviderException e) {
            jdkOnXslt3 = e.code().name(); // XSLT 3.0 needs Saxon: an explicit error, never a silent switch
        }
        String denied;
        try {
            xslt(jdk, "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:template match='/'>"
                    + "<xsl:copy-of select=\"document('file:///etc/hosts')\"/></xsl:template></xsl:stylesheet>", Params.none());
            denied = "read?!";
        } catch (ProviderException e) {
            denied = e.code().name();
        }
        ByteArrayOutputStream nativeOut = new ByteArrayOutputStream(); // the same extraction, natively and streaming
        Pipeline.run(XmlEngine.secure(), Transform.records("/orders/order", Namespaces.none()).required("id", "@id", FieldType.LONG).toCsv(io.github.xmlith.transform.CsvOptions.rfc4180()),
                XmlSource.bytes(XML), io.github.xmlith.pipeline.OutputTarget.stream(nativeOut), PipelineOptions.provisional());
        return "xpath-jdk=" + over + " xpath-saxon=" + ids + " xslt1-jdk=" + jdkOut + " xslt3-saxon=" + saxonOut + " jdk-on-xslt3=" + jdkOnXslt3
                + " document()=" + denied + " native-csv=" + nativeOut.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").trim().replace('\n', '|');
    }

    public static void main(String[] args) {
        System.out.println(run());
    }
}
