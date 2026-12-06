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
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.xml.XMLConstants;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.JdkProvider;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XmlProvider;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.Transform;

/** Documentation example: migrating TransformerFactory code to an explicit provider, or to a native record transform. */
public final class FromXsltExample {
    private FromXsltExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = "<orders><order id='1'><total>9.50</total></order><order id='2'><total>3.00</total></order></orders>"
            .getBytes(StandardCharsets.UTF_8);
    static final byte[] XSL = ("<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
            + "<xsl:output method='text'/><xsl:param name='sep'/><xsl:template match='/'>"
            + "<xsl:for-each select='//order'><xsl:value-of select='@id'/>,<xsl:value-of select='total'/>"
            + "<xsl:value-of select='$sep'/></xsl:for-each></xsl:template></xsl:stylesheet>").getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        // tag::before[]
        TransformerFactory tf = TransformerFactory.newInstance();           // whichever factory discovery finds
        tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        Transformer t = tf.newTransformer(new StreamSource(new ByteArrayInputStream(XSL)));
        t.setParameter("sep", ";");
        ByteArrayOutputStream before = new ByteArrayOutputStream();
        t.transform(new StreamSource(new ByteArrayInputStream(XML)), new StreamResult(before));
        // end::before[]

        // tag::after[]
        // once per application: the provider and the compiled stylesheet are thread-safe
        XmlProvider jdk = JdkProvider.create(ProviderPolicy.secureDefaults()); // chosen in code, no discovery
        CompiledStylesheet stylesheet = jdk.compileStylesheet(XmlSource.bytes(XSL));
        ByteArrayOutputStream after = new ByteArrayOutputStream();
        stylesheet.transform(jdk.load(XmlSource.bytes(XML)), Params.none().with("sep", ";"),
                io.github.xmlith.jaxp.OutputTarget.stream(after));            // "1,9.50;2,3.00;"
        // end::after[]
        check(before.toString(StandardCharsets.UTF_8).equals("1,9.50;2,3.00;"), "JDK " + before);
        check(after.toString(StandardCharsets.UTF_8).equals("1,9.50;2,3.00;"), "provider " + after);

        // tag::native[]
        ByteArrayOutputStream csv = new ByteArrayOutputStream();
        Pipeline.run(XmlEngine.secure(), Transform.records("/orders/order", Namespaces.none())
                        .required("id", "@id", FieldType.LONG)
                        .field("total", "total", FieldType.DECIMAL)
                        .toCsv(CsvOptions.rfc4180()),
                XmlSource.bytes(XML), OutputTarget.stream(csv), PipelineOptions.staged()); // streaming, constant memory
        // end::native[]
        String rows = csv.toString(StandardCharsets.UTF_8);
        check(rows.equals("id,total\r\n1,9.50\r\n2,3.00\r\n"), "csv " + rows.replace("\r\n", "|"));
        System.out.println("FromXsltExample OK");
    }
}
