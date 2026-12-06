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
package io.github.xmlith.bench;

import com.ctc.wstx.stax.WstxInputFactory;
import com.fasterxml.aalto.stax.InputFactoryImpl;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.codehaus.stax2.XMLInputFactory2;
import org.codehaus.stax2.io.Stax2ByteArraySource;

/**
 * Competitor StAX providers, each instantiated explicitly (never through the service loader,
 * which would let Woodstox on the classpath replace the JDK parser) and configured with the
 * frozen semantic settings (docs/performance/methodology.md):
 * namespace-aware, no DTD support, no external entities, no coalescing, entity replacement on.
 */
public enum StaxEngine {
    JDK {
        @Override
        public XMLInputFactory newFactory() {
            XMLInputFactory f = configure(XMLInputFactory.newDefaultFactory());
            // OD-003: JDK 24+ ships stricter default JAXP processing limits that reject the valid 100 MiB corpus
            // documents; pin every jdk.xml.* limit to its JDK 21 default so the contract is identical on 21 and 25.
            for (String[] kv : JDK21_LIMITS) {
                f.setProperty(kv[0], kv[1]);
            }
            return f;
        }

        @Override
        public String version() {
            return "JDK " + System.getProperty("java.runtime.version") + " (" + newFactory().getClass().getName() + ")";
        }
    },
    WOODSTOX {
        @Override
        public XMLInputFactory newFactory() {
            return configure(new WstxInputFactory());
        }

        @Override
        public String version() {
            return "woodstox-core " + WstxInputFactory.class.getPackage().getImplementationVersion();
        }
    },
    AALTO {
        @Override
        public XMLInputFactory newFactory() {
            return configure(new InputFactoryImpl());
        }

        @Override
        public String version() {
            return "aalto-xml " + InputFactoryImpl.class.getPackage().getImplementationVersion();
        }
    };

    /** JDK 21 default values of the JAXP processing limits (Java 21 java.xml module documentation). */
    static final String[][] JDK21_LIMITS = {
        {"jdk.xml.entityExpansionLimit", "64000"},
        {"jdk.xml.elementAttributeLimit", "10000"},
        {"jdk.xml.maxOccurLimit", "5000"},
        {"jdk.xml.totalEntitySizeLimit", "50000000"},
        {"jdk.xml.maxGeneralEntitySizeLimit", "0"},
        {"jdk.xml.maxParameterEntitySizeLimit", "1000000"},
        {"jdk.xml.entityReplacementLimit", "3000000"},
        {"jdk.xml.maxElementDepth", "0"},
        {"jdk.xml.maxXMLNameLimit", "1000"}};

    public abstract XMLInputFactory newFactory();

    public abstract String version();

    /**
     * Creates a reader over in-memory bytes using the provider's fastest public API for byte
     * arrays (Stax2 byte-array source where available).
     */
    public XMLStreamReader open(XMLInputFactory f, byte[] data) throws XMLStreamException {
        if (f instanceof XMLInputFactory2 f2) {
            return f2.createXMLStreamReader(new Stax2ByteArraySource(data, 0, data.length));
        }
        return f.createXMLStreamReader(new java.io.ByteArrayInputStream(data));
    }

    static XMLInputFactory configure(XMLInputFactory f) {
        f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, Boolean.TRUE);
        f.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        f.setProperty(XMLInputFactory.IS_COALESCING, Boolean.FALSE);
        f.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, Boolean.TRUE);
        f.setXMLResolver((publicId, systemId, baseUri, ns) -> {
            throw new XMLStreamException("external resolution denied: " + systemId);
        });
        return f;
    }
}
