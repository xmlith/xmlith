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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.IndexSource;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.query.QueryValue;
import io.github.xmlith.query.Strategy;
import io.github.xmlith.query.XmlIndex;

/** Documentation example: migrating DOM + XPath to native PathExpr (streaming or indexed). */
public final class FromDomXpathExample {
    private FromDomXpathExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = "<lib><book><title>A</title></book><book><title>B</title></book></lib>".getBytes(StandardCharsets.UTF_8);

    static String text(QueryValue v) {
        return new String(v.utf8Array(), v.utf8Offset(), v.utf8Length(), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        // tag::before[]
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newDefaultInstance();
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document dom = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(XML));   // the whole tree in memory
        NodeList nodes = (NodeList) XPathFactory.newDefaultInstance().newXPath()
                .evaluate("/lib/book/title", dom, XPathConstants.NODESET);
        List<String> before = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            before.add(nodes.item(i).getTextContent());
        }
        // end::before[]

        // tag::streaming[]
        XmlEngine engine = XmlEngine.secure();
        QueryPlan plan = Query.compile("/lib/book/title", Namespaces.none()); // PathExpr, not XPath
        // plan.strategy() == Strategy.STREAMABLE
        List<String> streamed = new ArrayList<>();
        plan.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> streamed.add(text(v)));
        // end::streaming[]
        check(plan.strategy() == Strategy.STREAMABLE, "strategy " + plan.strategy());
        check(streamed.equals(before), "streamed " + streamed);

        // tag::index[]
        List<String> indexed = new ArrayList<>();
        try (XmlIndex index = XmlIndex.build(engine, IndexSource.copyOf(XML))) { // bounded structural index
            plan.run(index, Bindings.none(), v -> indexed.add(text(v)));            // run many queries against it
        }
        // end::index[]
        check(indexed.equals(before), "indexed " + indexed);
        System.out.println("FromDomXpathExample OK");
    }
}
