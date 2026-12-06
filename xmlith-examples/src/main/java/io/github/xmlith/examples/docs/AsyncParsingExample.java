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

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.core.AsyncXmlFeeder;
import io.github.xmlith.core.XmlEngine;

/** Documentation example: nonblocking parsing (docs/guides/async-parsing.md). */
public final class AsyncParsingExample {

    public static void main(String[] args) throws Exception {
        // tag::feeder[]
        XmlEngine engine = XmlEngine.secure();
        byte[] xml = "<prices><p sku='A'>9.50</p><p sku='B'>12.00</p><p sku='C'>0.99</p></prices>".getBytes(StandardCharsets.UTF_8);
        List<String> prices = new ArrayList<>();
        int position = 0;
        try (AsyncXmlFeeder feeder = engine.openAsync()) {
            String sku = null;
            boolean done = false;
            while (!done) {
                switch (feeder.poll()) {
                    case EVENT -> {
                        XmlCursor event = feeder.cursor();                 // accessors of the current event only
                        if (event.event() == XmlEvent.START_ELEMENT && event.localName().equals("p")) {
                            sku = event.attributeValue(event.attributeIndex("", "sku")).asString();
                        } else if (event.event() == XmlEvent.TEXT && sku != null) {
                            prices.add(sku + "=" + event.text().asDecimal());
                            sku = null;
                        }
                    }
                    case NEED_INPUT -> {
                        if (position == xml.length) {
                            feeder.endOfInput();                           // an empty chunk is not the end
                        } else {
                            int chunk = Math.min(7, xml.length - position); // any chunking gives the same events
                            position += feeder.feed(xml, position, chunk); // copies the accepted bytes
                        }
                    }
                    case END -> done = true;                               // complete and well-formed
                    case ERROR -> throw feeder.failure();
                }
            }
        }
        // end::feeder[]
        check(List.of("A=9.50", "B=12.00", "C=0.99"), prices);

        // tag::bytebuffer[]
        ByteBuffer network = ByteBuffer.wrap(xml);                         // stands in for bytes read from a channel
        int elements = 0;
        try (AsyncXmlFeeder feeder = engine.openAsync()) {
            for (AsyncXmlFeeder.Status s = feeder.poll(); s != AsyncXmlFeeder.Status.END; s = feeder.poll()) {
                if (s == AsyncXmlFeeder.Status.ERROR) {
                    throw feeder.failure();
                }
                if (s == AsyncXmlFeeder.Status.NEED_INPUT) {
                    if (!network.hasRemaining()) {
                        feeder.endOfInput();
                    } else {
                        ByteBuffer chunk = network.slice(network.position(), Math.min(16, network.remaining()));
                        int accepted = feeder.feed(chunk);                 // advances chunk's position
                        network.position(network.position() + accepted);
                    }
                } else if (feeder.cursor().event() == XmlEvent.START_ELEMENT) {
                    elements++;
                }
            }
        }
        // end::bytebuffer[]
        check(4, elements);

        // tag::errors[]
        XmlException malformed = runToFailure(engine, "<a><b></a>".getBytes(StandardCharsets.UTF_8), false);
        XmlException cancelled = runToFailure(engine, xml, true);
        // end::errors[]
        check(XmlErrorCode.MISMATCHED_END_TAG, malformed.code());
        check(XmlErrorCode.CANCELLED, cancelled.code());
    }

    // tag::run-to-failure[]
    static XmlException runToFailure(XmlEngine engine, byte[] xml, boolean cancelEarly) {
        try (AsyncXmlFeeder feeder = engine.openAsync()) {
            int position = 0;
            for (;;) {
                switch (feeder.poll()) {
                    case EVENT -> {
                        if (cancelEarly) {
                            feeder.cancel();                               // from any code path; never blocks
                        }
                    }
                    case NEED_INPUT -> {
                        if (position == xml.length) {
                            feeder.endOfInput();
                        } else {
                            position += feeder.feed(xml, position, xml.length - position);
                        }
                    }
                    case END -> {
                        return null;
                    }
                    case ERROR -> {
                        return feeder.failure();                           // terminal: every later poll returns ERROR
                    }
                }
            }
        }
    }
    // end::run-to-failure[]

    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
