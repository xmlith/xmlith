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
package io.github.xmlith.validate;

import io.github.xmlith.XmlErrorCode;

/**
 * One located schema compilation problem. {@code document} is the opaque schema system id, never an
 * absolute local path; {@code component} names the schema construct (for example {@code complexType 'Order'}).
 */
public record SchemaDiagnostic(XmlErrorCode code, String document, long line, long column, String component, String message) {
    @Override
    public String toString() {
        return code + " " + document + ":" + line + ":" + column + (component.isEmpty() ? "" : " [" + component + "]") + " " + message;
    }
}
