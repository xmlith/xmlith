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
 * Counters of one transform execution.
 *
 * @param recordsSeen records selected by the record path (record transforms) or 1 (rewrite)
 * @param filtered records whose filter was false
 * @param rejected records rejected by the validation hook or by a contract violation under REJECT_RECORD
 * @param emitted output records (record transforms) or kept filtered elements (rewrite)
 * @param removed removed elements (rewrite)
 * @param firstRejection the first contract violation of a rejected record, or null
 * @param typeMismatches non-strict expression diagnostic
 * @param bytesWritten output bytes
 * @param managedHighWater run memory high-water (bytes)
 */
public record TransformStats(long recordsSeen, long filtered, long rejected, long emitted, long removed, XmlException firstRejection,
        long typeMismatches, long bytesWritten, long managedHighWater) {
}
