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
package io.github.xmlith;

/**
 * Event kinds produced by an {@link XmlCursor}.
 *
 * <p>The secure profile never produces a DTD event: a DOCTYPE declaration is rejected with
 * {@link XmlErrorCode#DOCTYPE_PROHIBITED}. Whitespace outside the document element is not
 * reported as {@link #TEXT}.
 */
public enum XmlEvent {
    START_DOCUMENT,
    START_ELEMENT,
    /** A run of character data between markup, with references expanded and line ends normalized. */
    TEXT,
    /** The content of one CDATA section, line ends normalized. */
    CDATA,
    COMMENT,
    PROCESSING_INSTRUCTION,
    END_ELEMENT,
    END_DOCUMENT
}
