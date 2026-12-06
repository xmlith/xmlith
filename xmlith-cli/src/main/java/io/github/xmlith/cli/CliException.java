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
package io.github.xmlith.cli;

import io.github.xmlith.XmlException;

/**
 * A command failure with its exit code and stable diagnostic code. Library failures keep their {@link XmlException}
 * (code, category, location); CLI-level failures use the codes USAGE, UNAVAILABLE, INTERNAL, IO_ERROR.
 */
final class CliException extends Exception {
    private static final long serialVersionUID = 1L;
    private final int exit;
    private final String code;
    private final transient XmlException xml;
    /** Category of a failure without an XmlException (provider bridges), else null. */
    private String category;

    private CliException(int exit, String code, String message, XmlException xml, Throwable cause) {
        super(message, cause);
        this.exit = exit;
        this.code = code;
        this.xml = xml;
    }

    static CliException usage(String message) {
        return new CliException(ExitCodes.USAGE, "USAGE", message, null, null);
    }

    static CliException unavailable(String code, String message) {
        return new CliException(ExitCodes.UNAVAILABLE, code, message, null, null);
    }

    static CliException io(String message, Throwable cause) {
        return new CliException(ExitCodes.IO, "IO_ERROR", message, null, cause);
    }

    static CliException internal(String message, Throwable cause) {
        return new CliException(ExitCodes.INTERNAL, "INTERNAL", message, null, cause);
    }

    /** A provider-bridge failure: its stable provider code; the exit code follows the native code or the category. */
    static CliException provider(io.github.xmlith.jaxp.ProviderException e) {
        int exit = e.nativeCode() != null ? ExitCodes.of(e.nativeCode()) : ExitCodes.of(e.category());
        CliException c = new CliException(exit, e.code().name(), e.getMessage(), null, e);
        c.category = e.category().name();
        return c;
    }

    /** A library failure; the exit code follows {@link ExitCodes#of}. */
    static CliException of(XmlException e) {
        return new CliException(ExitCodes.of(e.code()), e.code().name(), Diagnostics.rawMessage(e), e, e);
    }

    String category() {
        return xml != null ? xml.category().name() : category;
    }

    int exit() {
        return exit;
    }

    String code() {
        return code;
    }

    /** The library failure, or null for CLI-level failures. */
    XmlException xml() {
        return xml;
    }
}
