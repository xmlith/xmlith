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

import io.github.xmlith.XmlException;

/**
 * Receives output records. Implemented by the JSON, NDJSON, CSV and XML record writers and by callers.
 * Calls are synchronous (backpressure = blocking) and in document order.
 */
public interface RecordSink {
    /** Once, before the first record. */
    void open(OutputShape shape);

    /** One accepted record; the view is valid only during the call. */
    void accept(RecordView record);

    /** The input completed successfully; flush (publication decides commit). */
    void finish();

    /** Failure: release resources; never throws. */
    void abort(XmlException cause);
}
