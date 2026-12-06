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
import static io.github.xmlith.saxon.Canaries.b;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledXPath;
import io.github.xmlith.jaxp.JdkProvider;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.jaxp.XmlProvider;
import io.github.xmlith.project.Namespaces;

/**
 * Result equivalence of the JDK (XPath 1.0 / XSLT 1.0) and Saxon HE (XPath 1.0 compatibility mode / XSLT 3.0 running a
 * version="1.0" stylesheet) providers on the same inputs. Every case is compared; the cases where the providers
 * legitimately differ are listed in {@link #XPATH_DIVERGENT} with the reason and asserted to differ, so the documented
 * divergence list ({@code docs/interop/xpath-xslt.md}) stays true.
 */
class ProviderEquivalenceTest {
    static final XmlProvider JDK = JdkProvider.create(ProviderPolicy.secureDefaults());
    static final XmlProvider SAXON = SaxonProvider.create(ProviderPolicy.secureDefaults());

    static final String DOC = "<t:Transactions xmlns:t='urn:tx' xml:lang='en'>"
            + "<t:Transaction id='1' currency='USD'><t:Amount>150.5</t:Amount><t:Id>A</t:Id><t:Note>first <b>bold</b> note</t:Note>"
            + "<!--c1--></t:Transaction>"
            + "<t:Transaction id='2' currency='EUR'><t:Amount>99</t:Amount><t:Id>B</t:Id><?audit ok?></t:Transaction>"
            + "<t:Transaction id='3' currency='USD'><t:Amount>12</t:Amount><t:Id>C</t:Id><t:Note>x<![CDATA[<y>]]>z</t:Note>"
            + "</t:Transaction>"
            + "<t:Transaction id='4' currency='GBP'><t:Amount>1e3</t:Amount><t:Id> D </t:Id></t:Transaction>"
            + "</t:Transactions>";

    enum Kind { NUMBER, STRING, BOOLEAN, NODES }

    record Case(String expr, Kind kind) {
    }

    static final List<Case> XPATH = List.of(
            new Case("count(//t:Transaction)", Kind.NUMBER),
            new Case("sum(//t:Amount[. < 1000])", Kind.NUMBER),
            new Case("sum(//t:Amount)", Kind.NUMBER),
            new Case("floor(sum(//t:Amount[. < 1000]) div 2)", Kind.NUMBER),
            new Case("round(2.5) + round(-2.5) + ceiling(1.2)", Kind.NUMBER),
            new Case("1 div 0", Kind.NUMBER),
            new Case("number('12abc')", Kind.NUMBER),
            new Case("number(//t:Id)", Kind.NUMBER),
            new Case("string(//t:Id)", Kind.STRING),
            new Case("normalize-space(//t:Transaction[4]/t:Id)", Kind.STRING),
            new Case("concat((//t:Id)[1], '-', (//t:Id)[last()])", Kind.STRING),
            new Case("substring-before(string(//t:Note), ' ')", Kind.STRING),
            new Case("substring-after('a=b', '=')", Kind.STRING),
            new Case("substring('12345', 1.5, 2.6)", Kind.STRING),
            new Case("translate('abc', 'ab', 'AB')", Kind.STRING),
            new Case("string(//t:Transaction[3]/t:Note)", Kind.STRING),
            new Case("string(count(//t:Id) * 1.5)", Kind.STRING),
            new Case("string(1 div 3)", Kind.STRING),
            new Case("string(sum(//t:Amount))", Kind.STRING),
            new Case("local-name(/*)", Kind.STRING),
            new Case("namespace-uri(/*)", Kind.STRING),
            new Case("name(//t:Transaction[1]/@currency)", Kind.STRING),
            new Case("string(//processing-instruction('audit'))", Kind.STRING),
            new Case("boolean(//t:Transaction[@currency = 'GBP'])", Kind.BOOLEAN),
            new Case("//t:Amount = 99", Kind.BOOLEAN),
            new Case("//t:Amount > 1000", Kind.BOOLEAN),
            new Case("starts-with(//t:Id, 'A') and contains(string(//t:Note), 'bold')", Kind.BOOLEAN),
            new Case("lang('en')", Kind.BOOLEAN),
            new Case("not(//t:Missing)", Kind.BOOLEAN),
            new Case("'10' = 10.0", Kind.BOOLEAN),
            new Case("//t:Transaction[@currency = 'USD']/t:Id", Kind.NODES),
            new Case("//t:Transaction[t:Amount > 50]/@id", Kind.NODES),
            new Case("(//t:Transaction)[2]/@*", Kind.NODES),
            new Case("//t:Transaction[position() > 2]/t:Id", Kind.NODES),
            new Case("//t:Transaction[last()]/t:Amount", Kind.NODES),
            new Case("//t:Note/text()", Kind.NODES),
            new Case("//comment() | //processing-instruction()", Kind.NODES),
            new Case("//t:Note[1]/node()", Kind.NODES),
            new Case("//t:Id[. = 'B']/following::t:Id", Kind.NODES),
            new Case("//t:Id[. = 'C']/ancestor::*", Kind.NODES),
            new Case("//t:Transaction[t:Note]/preceding-sibling::t:Transaction/@id", Kind.NODES),
            new Case("/", Kind.NODES),
            new Case("id('1')", Kind.NODES));

    /** Cases whose results legitimately differ between the providers, with the reason. */
    static final Map<String, String> XPATH_DIVERGENT = Map.of(
            "sum(//t:Amount)", "D1: '1e3' is NaN under XPath 1.0 number() (no exponent syntax); Saxon's 1.0 compatibility "
                    + "mode casts untyped values with xs:double rules (1000)",
            "string(sum(//t:Amount))", "D1",
            "//t:Transaction[t:Amount > 50]/@id", "D1 (the '1e3' amount compares as NaN on the JDK, 1000 on Saxon)",
            "(//t:Transaction)[2]/@*", "D2: attribute-node order is implementation-dependent; the JDK DOM orders attributes "
                    + "by name, Saxon by document order");

    static final XPathOptions NS = XPathOptions.builder().namespaces(Namespaces.of("t", "urn:tx")).xpath10Compatibility(true).build();

    static Object eval(XmlProvider p, Case c, Params params, XPathOptions o) {
        ProviderDocument d = p.load(XmlSource.bytes(b(DOC)));
        CompiledXPath x = p.compileXPath(c.expr(), o);
        return switch (c.kind()) {
            case NUMBER -> x.evaluateNumber(d, params);
            case STRING -> x.evaluateString(d, params);
            case BOOLEAN -> x.evaluateBoolean(d, params);
            case NODES -> x.evaluateNodes(d, params);
        };
    }

    static String outcome(XmlProvider p, Case c) {
        try {
            return String.valueOf(eval(p, c, Params.none(), NS));
        } catch (RuntimeException e) {
            return "ERROR " + e.getMessage();
        }
    }

    @Test
    void xpath10ExpressionsGiveEqualResults() {
        Map<String, String> diverged = new LinkedHashMap<>();
        for (Case c : XPATH) {
            String j = outcome(JDK, c);
            String s = outcome(SAXON, c);
            if (!j.equals(s)) {
                diverged.put(c.expr(), "jdk=" + j + " saxon=" + s);
            }
        }
        assertEquals(XPATH_DIVERGENT.keySet(), diverged.keySet(), "divergences: " + diverged);
    }

    @Test
    void typedVariablesGiveEqualResults() {
        XPathOptions o = XPathOptions.builder().namespaces(Namespaces.of("t", "urn:tx")).xpath10Compatibility(true)
                .variable("cur", ParamType.STRING).variable("min", ParamType.NUMBER).variable("flag", ParamType.BOOLEAN).build();
        Case c = new Case("count(//t:Transaction[@currency = $cur and t:Amount > $min]) + number($flag)", Kind.NUMBER);
        for (String cur : new String[] {"USD", "EUR", "XXX"}) {
            for (double min : new double[] {0, 50, 1000}) {
                Params p = Params.none().with("cur", cur).with("min", min).with("flag", min > 10);
                assertEquals(eval(JDK, c, p, o), eval(SAXON, c, p, o), cur + " " + min);
            }
        }
    }


    static final String XSL = "<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='1.0'"
            + " xmlns:t='urn:tx' exclude-result-prefixes='t'>";

    static final Map<String, String> SHEETS = new LinkedHashMap<>();

    static {
        SHEETS.put("identity", XSL + "<xsl:template match='@*|node()'><xsl:copy><xsl:apply-templates select='@*|node()'/>"
                + "</xsl:copy></xsl:template></xsl:stylesheet>");
        SHEETS.put("sort-and-format", XSL + "<xsl:output method='xml' omit-xml-declaration='yes'/>"
                + "<xsl:template match='/'><list><xsl:for-each select='//t:Transaction[t:Amount &lt; 1000]'>"
                + "<xsl:sort select='t:Amount' data-type='number' order='descending'/>"
                + "<item id='{@id}' rank='{position()}'><xsl:value-of select=\"format-number(t:Amount, '#,##0.00')\"/></item>"
                + "</xsl:for-each></list></xsl:template></xsl:stylesheet>");
        SHEETS.put("modes-and-named-templates", XSL + "<xsl:param name='label' select=\"'L'\"/><xsl:param name='factor' select='1'/>"
                + "<xsl:template match='/'><out label='{$label}'><xsl:apply-templates select='//t:Transaction' mode='sum'/>"
                + "<xsl:call-template name='total'><xsl:with-param name='n' select='count(//t:Transaction)'/></xsl:call-template>"
                + "</out></xsl:template><xsl:template match='t:Transaction' mode='sum'>"
                + "<xsl:choose><xsl:when test='@currency = \"USD\"'><usd><xsl:value-of select='t:Amount * $factor'/></usd></xsl:when>"
                + "<xsl:otherwise><other cur='{@currency}'/></xsl:otherwise></xsl:choose></xsl:template>"
                + "<xsl:template name='total'><xsl:param name='n'/><total n='{$n}'/></xsl:template></xsl:stylesheet>");
        SHEETS.put("keys-number-elements", XSL + "<xsl:key name='byCur' match='t:Transaction' use='@currency'/>"
                + "<xsl:template match='/'><r><xsl:for-each select=\"key('byCur', 'USD')\"><xsl:element name='e{@id}'>"
                + "<xsl:attribute name='n'><xsl:number/></xsl:attribute><xsl:copy-of select='t:Id/text()'/></xsl:element>"
                + "</xsl:for-each><xsl:copy-of select='//comment()'/><xsl:processing-instruction name='done'>yes"
                + "</xsl:processing-instruction></r></xsl:template></xsl:stylesheet>");
        SHEETS.put("text-output", XSL + "<xsl:output method='text'/><xsl:template match='/'>"
                + "<xsl:for-each select='//t:Transaction'><xsl:value-of select='concat(@id, \":\", normalize-space(t:Id), \";\")'/>"
                + "</xsl:for-each><xsl:value-of select='translate(\"abc\", \"abc\", \"ABC\")'/></xsl:template></xsl:stylesheet>");
        SHEETS.put("strip-space-and-copy", XSL + "<xsl:strip-space elements='*'/><xsl:template match='/'>"
                + "<copy><xsl:copy-of select='//t:Note'/></copy></xsl:template></xsl:stylesheet>");
    }

    static String transform(XmlProvider p, String sheet, Params params) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        p.compileStylesheet(XmlSource.bytes(b(sheet))).transform(p.load(XmlSource.bytes(b(DOC))), params, OutputTarget.stream(out));
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void xslt10StylesheetsGiveEqualResults() {
        List<String> diverged = new ArrayList<>();
        for (Map.Entry<String, String> e : SHEETS.entrySet()) {
            for (Params params : List.of(Params.none(), Params.none().with("label", "X").with("factor", 2L))) {
                String j = transform(JDK, e.getValue(), params);
                String s = transform(SAXON, e.getValue(), params);
                boolean text = e.getKey().startsWith("text");
                if (!Objects.equals(text ? j : Canonical.of(j), text ? s : Canonical.of(s))) {
                    diverged.add(e.getKey() + ": jdk=" + j + " saxon=" + s);
                }
            }
        }
        assertEquals(List.of(), diverged);
    }
}
