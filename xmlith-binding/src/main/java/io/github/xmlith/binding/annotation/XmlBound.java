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
package io.github.xmlith.binding.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a record or POJO as bindable; the annotation processor generates {@code <Type>XmlCodec} in the same package.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.TYPE)
public @interface XmlBound {
    /** Default namespace of the child elements of this type ({@code ""} = no namespace). Attributes default to none. */
    String namespace() default "";

    Order order() default Order.SEQUENCE;

    Unknown unknownElements() default Unknown.REJECT;

    Unknown unknownAttributes() default Unknown.REJECT;

    /** Reserved and not supported: the annotation processor rejects a non-empty value (writers choose prefixes ns1, ns2, ...). */
    String[] prefixes() default {};
}
