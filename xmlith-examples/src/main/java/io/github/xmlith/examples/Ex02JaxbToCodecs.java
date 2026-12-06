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

import jakarta.xml.bind.JAXBContext;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.examples.model.Book;
import io.github.xmlith.jaxb.JaxbRiBridge;

/**
 * Migration: JAXB -> generated codecs. Keep the Jakarta-annotated model, add {@code xmlith-binding-processor} to the
 * annotation-processor path and read/write with {@link XmlBinder} (no reflection). Models outside the native subset use
 * the explicit JAXB RI bridge ({@code xmlith-jaxb-jakarta}) - chosen in code, never as a silent fallback.
 */
public final class Ex02JaxbToCodecs {
    static final byte[] XML = "<book id='b1'><title>XML &amp; you</title><price>12.50</price></book>".getBytes(StandardCharsets.UTF_8);

    public static String run() throws Exception {
        XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(Ex02JaxbToCodecs.class.getClassLoader()));
        Book viaCodec = binder.read(XML, Book.class);
        JAXBContext ctx = JAXBContext.newInstance(Book.class);
        Book viaRi = (Book) ctx.createUnmarshaller().unmarshal(new ByteArrayInputStream(XML)); // what the application did before
        Book viaBridge = JaxbRiBridge.of(ctx).read(XML, Book.class);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        binder.write(viaCodec, Book.class, out);
        return "codec=" + viaCodec + " equalsRi=" + viaCodec.equals(viaRi) + " equalsBridge=" + viaCodec.equals(viaBridge) + " written="
                + out.toString(StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        System.out.println(run());
    }
}
