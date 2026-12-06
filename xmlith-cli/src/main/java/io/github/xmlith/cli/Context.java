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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** What a command runs against: standard streams, diagnostics, cancellation and the optional-module registries. */
final class Context {
    final InputStream stdin;
    final OutputStream stdout;
    final Diagnostics diag;
    final Cancellation cancel;
    final TypedAdapters adapters;
    final XsltProviders xslt;
    /** {@code --param NAME=VALUE} values of an XSLT run. */
    java.util.List<String> xsltParams = java.util.List.of();
    /** {@code --stylesheet-root}: the approved stylesheet-module directory, or null (deny-all). */
    java.nio.file.Path stylesheetRoot;
    /** Diagnostic name of the current input (set by the command once known), or null. */
    String source;

    Context(InputStream stdin, OutputStream stdout, Diagnostics diag, Cancellation cancel, TypedAdapters adapters, XsltProviders xslt) {
        this.stdin = stdin;
        this.stdout = stdout;
        this.diag = diag;
        this.cancel = cancel;
        this.adapters = adapters;
        this.xslt = xslt;
    }

    /** Writes UTF-8 text to standard output (data only); write failures are I/O failures (exit 3). */
    void print(String s) throws CliException {
        try {
            stdout.write(s.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw CliException.io("cannot write standard output: " + e.getMessage(), e);
        }
    }
}
