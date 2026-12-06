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

/**
 * How an {@code OFFSET_DATE_TIME} value maps. Destinations store an instant; none of Arrow, Parquet or
 * PostgreSQL keeps the per-value offset, so the choice is explicit.
 */
public enum OffsetPolicy {
    /** Instant only (UTC-normalized): the original offset is dropped. Lossy; must be chosen explicitly. */
    INSTANT_ONLY,
    /** Instant plus a companion column {@code <name>__offset} with the original offset in seconds. Lossless. */
    INSTANT_WITH_OFFSET
}
