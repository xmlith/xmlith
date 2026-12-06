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
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.stax.XmlEngineInputFactory;
import io.github.xmlith.transform.Transform;

/**
 * Migration: StAX -> native. (1) Existing StAX code keeps working on the native kernel by swapping the factory;
 * (2) the native cursor; (3) compiled extraction replaces the hand-written loop entirely.
 */
public final class Ex01StaxToNative {
    static final byte[] XML = "<orders><order id='1'><total>9.50</total></order><order id='2'><total>3.00</total></order></orders>"
            .getBytes(StandardCharsets.UTF_8);

    static List<String> stax(XMLInputFactory f) throws Exception {
        List<String> totals = new ArrayList<>();
        XMLStreamReader r = f.createXMLStreamReader(new ByteArrayInputStream(XML));
        while (r.hasNext()) {
            if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("total")) {
                totals.add(r.getElementText());
            }
        }
        r.close();
        return totals;
    }

    public static String run() throws Exception {
        List<String> jdk = stax(XMLInputFactory.newDefaultFactory());
        List<String> nativeStax = stax(new XmlEngineInputFactory()); // the only change: the factory (opt-in, not global)
        int elements = 0;
        try (XmlCursor c = XmlEngine.secure().open(XmlSource.bytes(XML))) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                if (e == XmlEvent.START_ELEMENT) {
                    elements++;
                }
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Pipeline.run(XmlEngine.secure(), Transform.records("/orders/order", Namespaces.none()).required("id", "@id", FieldType.LONG)
                .field("total", "total", FieldType.DECIMAL).toNdjson(), XmlSource.bytes(XML), OutputTarget.stream(out), PipelineOptions.provisional());
        return "jdk=" + jdk + " native-stax=" + nativeStax + " cursor-elements=" + elements + " extraction=" + out.toString(StandardCharsets.UTF_8).trim()
                .replace('\n', '|');
    }

    public static void main(String[] args) throws Exception {
        System.out.println(run());
    }
}
