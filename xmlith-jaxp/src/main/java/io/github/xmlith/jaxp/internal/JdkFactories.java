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
package io.github.xmlith.jaxp.internal;

import javax.xml.transform.TransformerFactory;
import javax.xml.xpath.XPathFactory;

/**
 * Source of JDK JAXP factory instances. The only production implementation is {@link #DEFAULT}, which uses
 * {@code newDefaultInstance()}: the JDK built-in implementations, never a lookup through system properties,
 * {@code jaxp.properties} or {@code ServiceLoader}. Tests substitute factories that refuse a security setting to
 * prove the bridge fails closed.
 */
public interface JdkFactories {
    JdkFactories DEFAULT = new JdkFactories() {
        @Override
        public TransformerFactory transformerFactory() {
            return TransformerFactory.newDefaultInstance();
        }

        @Override
        public XPathFactory xpathFactory() {
            return XPathFactory.newDefaultInstance();
        }
    };

    TransformerFactory transformerFactory();

    XPathFactory xpathFactory();
}
