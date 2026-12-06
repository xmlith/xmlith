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
package io.github.xmlith.pipeline.typed;

import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.TransformReport;

/**
 * Outcome of a STAGED or PROVISIONAL typed run.
 *
 * @param transform the publication report (status, records, validation, failure)
 * @param rows rows handed to the sink in typed batches (after a PROVISIONAL failure: only complete chunks; rows of a
 *     partially filled chunk are not delivered)
 * @param rejected records rejected by mapping conversion under REJECT_RECORD
 * @param firstRejection the first such error, or null
 * @param logicalBytes canonical logical bytes of the rows when digested, else native typed bytes
 * @param sha256 canonical typed-value digest of the rows ({@code TypedOptions.digest}; null otherwise or if the run did not finish)
 * @param memoryHighWater peak of the run's {@link BatchMemory}
 */
public record TypedReport(TransformReport transform, long rows, long rejected, XmlException firstRejection, long logicalBytes, String sha256,
        long memoryHighWater) {
    public boolean committed() {
        return transform.committed();
    }
}
