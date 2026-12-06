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

/** Unit of a timestamp column: values are counts of this unit since 1970-01-01T00:00. */
public enum TimestampUnit {
    MILLIS(1_000L, 1_000_000),
    MICROS(1_000_000L, 1_000),
    NANOS(1_000_000_000L, 1);

    private final long perSecond;
    private final int nanosPerUnit;

    TimestampUnit(long perSecond, int nanosPerUnit) {
        this.perSecond = perSecond;
        this.nanosPerUnit = nanosPerUnit;
    }

    public long perSecond() {
        return perSecond;
    }

    public int nanosPerUnit() {
        return nanosPerUnit;
    }
}
