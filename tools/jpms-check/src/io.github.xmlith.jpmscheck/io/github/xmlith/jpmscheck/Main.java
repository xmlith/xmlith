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
package io.github.xmlith.jpmscheck;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Query;
import io.github.xmlith.stax.XmlEngineInputFactory;
import io.github.xmlith.transform.Transform;

/** Exercises the public API of the native modules; the same output is expected on the module path and the class path. */
public final class Main {
    public static void main(String[] args) throws Exception {
        byte[] xml = "<r><i><x>1</x></i><i><x>2</x></i></r>".getBytes(StandardCharsets.UTF_8);
        XmlEngine e = XmlEngine.secure();
        int events = 0;
        try (XmlCursor c = e.open(XmlSource.bytes(xml))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                events++;
            }
        }
        String strategy = Query.compile("/r/i/x", Namespaces.none()).strategy().name();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformReport r = Pipeline.run(e, Transform.records("/r/i", Namespaces.none()).field("x", "x", FieldType.LONG).toNdjson(),
                XmlSource.bytes(xml), OutputTarget.stream(out), PipelineOptions.provisional());
        XMLStreamReader sr = new XmlEngineInputFactory().createXMLStreamReader(new ByteArrayInputStream(xml));
        int stax = 0;
        while (sr.hasNext()) {
            sr.next();
            stax++;
        }
        sr.close();
        int[] sax = new int[1];
        org.xml.sax.XMLReader xr = new io.github.xmlith.sax.XmlEngineSAXParserFactory().newSAXParser().getXMLReader();
        xr.setContentHandler(new org.xml.sax.helpers.DefaultHandler() {
            @Override
            public void startElement(String uri, String local, String q, org.xml.sax.Attributes a) {
                sax[0]++;
            }
        });
        xr.parse(new org.xml.sax.InputSource(new ByteArrayInputStream(xml)));
        io.github.xmlith.jaxp.XmlProvider jdk = io.github.xmlith.jaxp.JdkProvider.create(io.github.xmlith.jaxp.ProviderPolicy.secureDefaults());
        double jdkSum = jdk.compileXPath("sum(//x)", io.github.xmlith.jaxp.XPathOptions.none()).evaluateNumber(jdk.load(XmlSource.bytes(xml)),
                io.github.xmlith.jaxp.Params.none());
        io.github.xmlith.jaxp.XmlProvider saxon = io.github.xmlith.saxon.SaxonProvider.create(io.github.xmlith.jaxp.ProviderPolicy.secureDefaults());
        String saxonJoin = saxon.compileXPath("string-join(//x, '+')", io.github.xmlith.jaxp.XPathOptions.none()).evaluateString(
                saxon.load(XmlSource.bytes(xml)), io.github.xmlith.jaxp.Params.none());
        System.out.println("JPMS-CHECK providers jdkSum=" + jdkSum + " saxonJoin=" + saxonJoin);
        System.out.println("JPMS-CHECK cursorEvents=" + events + " queryStrategy=" + strategy + " emitted=" + r.emitted() + " ndjson="
                + out.toString(StandardCharsets.UTF_8).replace("\n", "\\n") + " staxEvents=" + stax + " saxElements=" + sax[0]);
        System.out.println("JPMS-CHECK namedModule=" + Main.class.getModule().isNamed() + " coreModule=" + XmlEngine.class.getModule().getName());
    }
}
