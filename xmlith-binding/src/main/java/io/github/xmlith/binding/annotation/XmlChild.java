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

/** Maps a record component, field or getter to a child element (or to the item element of a {@code List<T>}). */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD})
public @interface XmlChild {
    /** Marker: use the enclosing type's namespace. */
    String INHERIT = "\u0000inherit";
    /** Marker: no default value. */
    String NO_DEFAULT = "\u0000none";
    /** Marker for {@link #maxOccurs()}: unbounded (still limited by BindingOptions.maxListSize). */
    int UNBOUNDED = -1;

    /** Local name; default: the component, field or property name. */
    String name() default "";

    String namespace() default INHERIT;

    boolean required() default false;

    /** Accepts xsi:nil; requires a {@code Nillable<T>} type (absent and nil stay distinct). */
    boolean nillable() default false;

    /** Lists only. */
    int minOccurs() default 0;

    /** Lists only. */
    int maxOccurs() default UNBOUNDED;

    /** Lexical value used when the element is absent (simple types only; validated at compile time). */
    String defaultValue() default NO_DEFAULT;
}
