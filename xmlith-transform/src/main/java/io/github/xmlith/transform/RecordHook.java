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
package io.github.xmlith.transform;

import io.github.xmlith.XmlEvent;

/**
 * SPI through which a fused pipeline observes every event of every record: validation obligations
 * are attached here by {@code xmlith-pipeline} so that {@code xmlith-transform} does not depend on {@code xmlith-validate}.
 * With a hook present the executor never skips a record subtree invisibly: it consumes and forwards every event.
 */
public interface RecordHook {
    /** A record element starts (its START_ELEMENT is the current cursor event and is passed to {@link #event} next). */
    void beginRecord(String namespaceUri, String localName, long ordinal);

    /** Every event from the record's START_ELEMENT to its END_ELEMENT inclusive. */
    void event(XmlEvent e);

    /**
     * After the record's END_ELEMENT: true if the record may be emitted, false if it is rejected (counted, never
     * output). Terminal failures are thrown.
     */
    boolean endRecord();
}
