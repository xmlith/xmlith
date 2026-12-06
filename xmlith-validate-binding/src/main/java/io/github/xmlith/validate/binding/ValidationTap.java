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
package io.github.xmlith.validate.binding;

import io.github.xmlith.XmlEvent;
import io.github.xmlith.binding.spi.EventTap;
import io.github.xmlith.validate.internal.RecordValidator;
import io.github.xmlith.validate.internal.Reservation;

/** Forwards the binding reader's events to the native validator while a record or document element is open. */
final class ValidationTap implements EventTap {
    final RecordValidator v;
    private final Reservation mem;
    boolean active;

    ValidationTap(RecordValidator v, Reservation mem) {
        this.v = v;
        this.mem = mem;
    }

    @Override
    public void event(XmlEvent e) {
        if (!active) {
            return;
        }
        switch (e) {
            case START_ELEMENT -> v.start();
            case END_ELEMENT -> {
                v.end();
                if (v.idle()) {
                    active = false;
                }
            }
            case TEXT, CDATA -> v.text();
            default -> {
            }
        }
    }

    @Override
    public void leaseEnded() {
        mem.release();
    }
}
