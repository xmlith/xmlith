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
package io.github.xmlith.jaxp;

import javax.xml.transform.ErrorListener;
import javax.xml.transform.Source;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathFactory;
import javax.xml.xpath.XPathFactoryConfigurationException;
import javax.xml.xpath.XPathFunctionResolver;
import javax.xml.xpath.XPathVariableResolver;
import io.github.xmlith.jaxp.internal.JdkFactories;

/** Providers that refuse or silently ignore one security setting: the bridge must reject them (fail closed). */
final class FakeFactories {
    private FakeFactories() {
    }

    static JdkFactories transformer(String refuseAttribute, String ignoreFeature, boolean dropResolver) {
        return new JdkFactories() {
            @Override
            public TransformerFactory transformerFactory() {
                return new Refusing(refuseAttribute, ignoreFeature, dropResolver);
            }

            @Override
            public XPathFactory xpathFactory() {
                return XPathFactory.newDefaultInstance();
            }
        };
    }

    /** An XPathFactory that does not implement setProperty (the JAXP base class throws UnsupportedOperationException). */
    static JdkFactories xpathWithoutProperties() {
        return new JdkFactories() {
            @Override
            public TransformerFactory transformerFactory() {
                return TransformerFactory.newDefaultInstance();
            }

            @Override
            public XPathFactory xpathFactory() {
                XPathFactory d = XPathFactory.newDefaultInstance();
                return new XPathFactory() {
                    @Override
                    public boolean isObjectModelSupported(String model) {
                        return d.isObjectModelSupported(model);
                    }

                    @Override
                    public void setFeature(String name, boolean value) throws XPathFactoryConfigurationException {
                        d.setFeature(name, value);
                    }

                    @Override
                    public boolean getFeature(String name) throws XPathFactoryConfigurationException {
                        return d.getFeature(name);
                    }

                    @Override
                    public void setXPathVariableResolver(XPathVariableResolver r) {
                        d.setXPathVariableResolver(r);
                    }

                    @Override
                    public void setXPathFunctionResolver(XPathFunctionResolver r) {
                        d.setXPathFunctionResolver(r);
                    }

                    @Override
                    public XPath newXPath() {
                        return d.newXPath();
                    }
                };
            }
        };
    }

    static final class Refusing extends TransformerFactory {
        private final TransformerFactory d = TransformerFactory.newDefaultInstance();
        private final String refuseAttribute;
        private final String ignoreFeature;
        private final boolean dropResolver;
        private Boolean ignoredRequest;

        Refusing(String refuseAttribute, String ignoreFeature, boolean dropResolver) {
            this.refuseAttribute = refuseAttribute;
            this.ignoreFeature = ignoreFeature;
            this.dropResolver = dropResolver;
        }

        @Override
        public Transformer newTransformer(Source source) throws TransformerConfigurationException {
            return d.newTransformer(source);
        }

        @Override
        public Transformer newTransformer() throws TransformerConfigurationException {
            return d.newTransformer();
        }

        @Override
        public Templates newTemplates(Source source) throws TransformerConfigurationException {
            return d.newTemplates(source);
        }

        @Override
        public Source getAssociatedStylesheet(Source s, String m, String t, String c) throws TransformerConfigurationException {
            return d.getAssociatedStylesheet(s, m, t, c);
        }

        @Override
        public void setURIResolver(URIResolver r) {
            if (!dropResolver) {
                d.setURIResolver(r);
            }
        }

        @Override
        public URIResolver getURIResolver() {
            return d.getURIResolver();
        }

        @Override
        public void setFeature(String name, boolean value) throws TransformerConfigurationException {
            if (name.equals(ignoreFeature)) {
                ignoredRequest = value;
            } else {
                d.setFeature(name, value);
            }
        }

        @Override
        public boolean getFeature(String name) {
            // an ignored setting reads back as not taken
            return name.equals(ignoreFeature) && ignoredRequest != null ? !ignoredRequest : d.getFeature(name);
        }

        @Override
        public void setAttribute(String name, Object value) {
            if (name.equals(refuseAttribute)) {
                throw new IllegalArgumentException("not recognized: " + name);
            }
            d.setAttribute(name, value);
        }

        @Override
        public Object getAttribute(String name) {
            return d.getAttribute(name);
        }

        @Override
        public void setErrorListener(ErrorListener l) {
            d.setErrorListener(l);
        }

        @Override
        public ErrorListener getErrorListener() {
            return d.getErrorListener();
        }
    }
}
