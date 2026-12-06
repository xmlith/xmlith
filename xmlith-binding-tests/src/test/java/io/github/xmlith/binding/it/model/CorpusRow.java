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
package io.github.xmlith.binding.it.model;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import io.github.xmlith.binding.Nillable;
import io.github.xmlith.binding.annotation.XmlAttr;
import io.github.xmlith.binding.annotation.XmlBound;
import io.github.xmlith.binding.annotation.XmlChild;
import io.github.xmlith.binding.annotation.XmlRoot;

/** One row of the shared semantic corpus (TypedCorpus) as a generated binding. */
@XmlBound
@XmlRoot(name = "r")
public record CorpusRow(@XmlAttr(required = true) Long id, @XmlChild(nillable = true) Nillable<String> s, String s2, Integer i, Long l,
        BigInteger bi, BigDecimal d, BigDecimal dr, BigDecimal dt, Double f, Boolean b, LocalDate dd, LocalDateTime ts, OffsetDateTime ot,
        @XmlChild(defaultValue = "42") Long df) {
}
