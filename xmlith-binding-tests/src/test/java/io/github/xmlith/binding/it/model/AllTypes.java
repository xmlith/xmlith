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
import io.github.xmlith.binding.annotation.XmlAttr;
import io.github.xmlith.binding.annotation.XmlBound;
import io.github.xmlith.binding.annotation.XmlChild;
import io.github.xmlith.binding.annotation.XmlRoot;

/** Every supported simple type as a required primitive element, an optional wrapper element and an attribute. */
@XmlBound(namespace = "urn:all")
@XmlRoot(name = "all")
public record AllTypes(
        @XmlAttr String aString, @XmlAttr Boolean aBoolean, @XmlAttr Byte aByte, @XmlAttr Short aShort, @XmlAttr Integer aInt,
        @XmlAttr Long aLong, @XmlAttr Float aFloat, @XmlAttr Double aDouble, @XmlAttr BigInteger aBigInteger,
        @XmlAttr BigDecimal aDecimal, @XmlAttr LocalDate aDate, @XmlAttr LocalDateTime aDateTime, @XmlAttr OffsetDateTime aOffset,
        @XmlAttr Kind aKind,
        @XmlChild(required = true) boolean pBoolean, @XmlChild(required = true) byte pByte, @XmlChild(required = true) short pShort,
        @XmlChild(required = true) int pInt, @XmlChild(required = true) long pLong, @XmlChild(required = true) float pFloat,
        @XmlChild(required = true) double pDouble,
        String eString, Boolean eBoolean, Byte eByte, Short eShort, Integer eInt, Long eLong, Float eFloat, Double eDouble,
        BigInteger eBigInteger, BigDecimal eDecimal, LocalDate eDate, LocalDateTime eDateTime, OffsetDateTime eOffset, Kind eKind) {
}
