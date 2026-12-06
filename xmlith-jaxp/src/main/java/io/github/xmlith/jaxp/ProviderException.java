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
package io.github.xmlith.jaxp;

import java.util.Objects;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;

/**
 * Deterministic failure of a provider bridge. The {@link #code()} is stable; the message is redacted (no quoted
 * provider text, URIs or local paths) and is not part of the contract.
 */
public class ProviderException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final ProviderErrorCode code;
    private final String provider;
    private final transient XmlErrorCode nativeCode;

    public ProviderException(ProviderErrorCode code, String provider, String message, XmlErrorCode nativeCode,
            Throwable cause) {
        super("[" + Objects.requireNonNull(code, "code") + "] " + message, cause);
        this.code = code;
        this.provider = provider == null ? "" : provider;
        this.nativeCode = nativeCode;
    }

    public ProviderException(ProviderErrorCode code, String provider, String message) {
        this(code, provider, message, null, null);
    }

    public ProviderErrorCode code() {
        return code;
    }

    public XmlErrorCategory category() {
        return code.category();
    }

    /** Name of the provider that failed ({@link ProviderCapabilities#name()}), or empty. */
    public String provider() {
        return provider;
    }

    /** The native parser's code when the native secure parser rejected an input or stylesheet, else null. */
    public XmlErrorCode nativeCode() {
        return nativeCode;
    }
}
