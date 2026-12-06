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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.w3c.dom.NodeList;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.IndexSource;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.query.QueryValue;
import io.github.xmlith.query.XmlIndex;

/**
 * Migration: DOM + XPath -> native PathExpr. Streaming for one pass, a bounded structural index for repeated queries.
 * (Standards XPath stays available through the explicit provider bridges of {@code xmlith-jaxp}/{@code xmlith-saxon}.)
 */
public final class Ex04DomXPathToNative {
    static final byte[] XML = "<lib><book><title>A</title></book><book><title>B</title></book></lib>".getBytes(StandardCharsets.UTF_8);

    static String text(QueryValue v) {
        return new String(v.utf8Array(), v.utf8Offset(), v.utf8Length(), StandardCharsets.UTF_8);
    }

    public static String run() throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newDefaultInstance();
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList nodes = (NodeList) XPathFactory.newDefaultInstance().newXPath().evaluate("/lib/book/title",
                dbf.newDocumentBuilder().parse(new ByteArrayInputStream(XML)), XPathConstants.NODESET);
        List<String> dom = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            dom.add(nodes.item(i).getTextContent());
        }
        XmlEngine engine = XmlEngine.secure();
        QueryPlan q = Query.compile("/lib/book/title", Namespaces.none());
        List<String> streamed = new ArrayList<>();
        q.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> streamed.add(text(v)));
        List<String> indexed = new ArrayList<>();
        try (XmlIndex ix = XmlIndex.build(engine, IndexSource.copyOf(XML))) {
            q.run(ix, Bindings.none(), v -> indexed.add(text(v)));
        }
        return "dom-xpath=" + dom + " native-streaming=" + streamed + " native-indexed=" + indexed + " plan=" + q.strategy();
    }

    public static void main(String[] args) throws Exception {
        System.out.println(run());
    }
}
