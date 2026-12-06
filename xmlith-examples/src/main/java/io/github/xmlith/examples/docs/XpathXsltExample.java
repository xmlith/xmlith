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
package io.github.xmlith.examples.docs;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.CompiledXPath;
import io.github.xmlith.jaxp.JdkProvider;
import io.github.xmlith.jaxp.NodeValue;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderCapabilities;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.TransformResult;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.jaxp.XmlProvider;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.query.Strategy;
import io.github.xmlith.saxon.SaxonProvider;

/** Documentation example: delegated XPath/XSLT through explicit provider bridges, and the native alternatives. */
public final class XpathXsltExample {
    private XpathXsltExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = ("<t:orders xmlns:t='urn:example:orders'>"
            + "<t:order id='1' currency='USD'><t:total>9.50</t:total></t:order>"
            + "<t:order id='2' currency='EUR'><t:total>3.00</t:total></t:order>"
            + "<t:order id='3' currency='USD'><t:total>12.25</t:total></t:order>"
            + "</t:orders>").getBytes(StandardCharsets.UTF_8);

    static final byte[] XSLT1 = ("<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'"
            + " xmlns:t='urn:example:orders'><xsl:output method='text'/><xsl:param name='currency'/>"
            + "<xsl:template match='/'><xsl:for-each select='//t:order[@currency = $currency]'>"
            + "<xsl:value-of select='@id'/>;</xsl:for-each></xsl:template></xsl:stylesheet>").getBytes(StandardCharsets.UTF_8);

    static final byte[] XSLT3 = ("<xsl:stylesheet version='3.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'"
            + " xmlns:t='urn:example:orders'><xsl:output method='text'/>"
            + "<xsl:template match='/'><xsl:value-of select=\"string-join(//t:order ! (@id || '=' || t:total), ',')\"/>"
            + "</xsl:template></xsl:stylesheet>").getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("xmlith-docs-xpath");
        // tag::xpath[]
        XmlProvider jdk = JdkProvider.create(ProviderPolicy.secureDefaults());   // XPath 1.0, XSLT 1.0
        ProviderDocument doc = jdk.load(XmlSource.bytes(XML));                   // native secure parse, then a DOM
        CompiledXPath sum = jdk.compileXPath("sum(//t:order[@currency = $c]/t:total)", XPathOptions.builder()
                .namespaces(Namespaces.of("t", "urn:example:orders"))
                .variable("c", ParamType.STRING)
                .build());                                                       // immutable, thread-safe, reusable
        double usd = sum.evaluateNumber(doc, Params.none().with("c", "USD"));   // 21.75
        // end::xpath[]
        check(usd == 21.75, "usd " + usd);
        CompiledXPath ids = jdk.compileXPath("//t:order/@id", XPathOptions.builder().namespaces(Namespaces.of("t", "urn:example:orders")).build());
        List<String> idValues = new ArrayList<>();
        for (NodeValue v : ids.evaluateNodes(doc, Params.none())) {
            idValues.add(v.value());
        }
        check(idValues.equals(List.of("1", "2", "3")), "ids " + idValues);

        // tag::capabilities[]
        ProviderCapabilities caps = jdk.capabilities();
        // caps.name() == "jdk", caps.xpathVersion() == "1.0", caps.xsltVersion() == "1.0"
        // caps.execution() == ProviderCapabilities.MATERIALIZED_PROVIDER (always: never a native path)
        // end::capabilities[]
        check(caps.name().equals("jdk") && caps.xpathVersion().equals("1.0") && caps.xsltVersion().equals("1.0"), "jdk caps " + caps);
        check(caps.execution().equals(ProviderCapabilities.MATERIALIZED_PROVIDER), "materialized");

        // tag::xslt[]
        CompiledStylesheet stylesheet = jdk.compileStylesheet(XmlSource.bytes(XSLT1)); // immutable, thread-safe
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        stylesheet.transform(doc, Params.none().with("currency", "USD"), OutputTarget.stream(out)); // "1;3;"

        Path file = dir.resolve("usd.txt");
        TransformResult result = stylesheet.transform(doc, Params.none().with("currency", "USD"),
                OutputTarget.file(file));   // staged beside the target, published atomically, never replaced
        // end::xslt[]
        check(out.toString(StandardCharsets.UTF_8).equals("1;3;"), "xslt " + out);
        check(result.published().equals(file) && Files.readString(file).equals("1;3;"), "file published");

        // tag::saxon[]
        XmlProvider saxon = SaxonProvider.create(ProviderPolicy.secureDefaults()); // XPath 3.1, XSLT 3.0 (optional module)
        ProviderDocument saxonDoc = saxon.load(XmlSource.bytes(XML));             // documents belong to one provider
        ByteArrayOutputStream out3 = new ByteArrayOutputStream();
        saxon.compileStylesheet(XmlSource.bytes(XSLT3))
                .transform(saxonDoc, Params.none(), OutputTarget.stream(out3));    // "1=9.50,2=3.00,3=12.25"
        // end::saxon[]
        check(out3.toString(StandardCharsets.UTF_8).equals("1=9.50,2=3.00,3=12.25"), "saxon " + out3);
        check(saxon.capabilities().xpathVersion().equals("3.1") && saxon.capabilities().xsltVersion().equals("3.0"), "saxon caps");

        // tag::no-fallback[]
        try {
            jdk.compileStylesheet(XmlSource.bytes(XSLT3)).transform(doc, Params.none(), OutputTarget.stream(out));
        } catch (ProviderException e) {
            // e.code() == ProviderErrorCode.XSLT_INVALID: the JDK provider never hands the work to Saxon
        }
        // end::no-fallback[]
        ProviderErrorCode code = null;
        try {
            jdk.compileStylesheet(XmlSource.bytes(XSLT3)).transform(doc, Params.none(), OutputTarget.stream(new ByteArrayOutputStream()));
        } catch (ProviderException e) {
            code = e.code();
        }
        check(code == ProviderErrorCode.XSLT_INVALID, "XSLT 3.0 on JDK: " + code);
        code = null;
        try {
            jdk.compileXPath("count(//order)", XPathOptions.none()).evaluateNumber(saxonDoc, Params.none());
        } catch (ProviderException e) {
            code = e.code();
        }
        check(code == ProviderErrorCode.DOCUMENT_MISMATCH, "document of another provider: " + code);

        // tag::denied[]
        byte[] reads = ("<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:template match='/'><xsl:copy-of select=\"document('file:///etc/hosts')\"/></xsl:template>"
                + "</xsl:stylesheet>").getBytes(StandardCharsets.UTF_8);
        try {
            jdk.compileStylesheet(XmlSource.bytes(reads)).transform(doc, Params.none(), OutputTarget.stream(out));
        } catch (ProviderException e) {
            // e.code() == ProviderErrorCode.RESOLUTION_DENIED; nothing was read or published
        }
        // end::denied[]
        code = null;
        ByteArrayOutputStream deniedOut = new ByteArrayOutputStream();
        try {
            jdk.compileStylesheet(XmlSource.bytes(reads)).transform(doc, Params.none(), OutputTarget.stream(deniedOut));
        } catch (ProviderException e) {
            code = e.code();
        }
        check(code == ProviderErrorCode.RESOLUTION_DENIED && deniedOut.size() == 0, "document() denied: " + code);

        // tag::native[]
        QueryPlan plan = Query.compile("/t:orders/t:order[@currency = 'USD']/t:total", Namespaces.of("t", "urn:example:orders"));
        // plan.strategy() == Strategy.STREAMABLE: one forward pass, no tree is built
        List<String> totals = new ArrayList<>();
        plan.stream(XmlEngine.secure(), XmlSource.bytes(XML), Bindings.none(),
                v -> totals.add(new String(v.utf8Array(), v.utf8Offset(), v.utf8Length(), StandardCharsets.UTF_8)));
        // totals == [9.50, 12.25]
        // end::native[]
        check(plan.strategy() == Strategy.STREAMABLE, "strategy " + plan.strategy());
        check(totals.equals(List.of("9.50", "12.25")), "native totals " + totals);
        System.out.println("XpathXsltExample OK");
    }
}
