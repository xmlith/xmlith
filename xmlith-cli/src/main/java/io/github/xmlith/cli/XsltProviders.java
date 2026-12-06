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

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * XSLT through the explicit provider bridges: {@code --provider jdk} runs the JDK XSLT 1.0 bridge
 * of {@code xmlith-jaxp} (JDK-only, always present); {@code --provider saxon} runs Saxon HE XSLT 3.0 through
 * {@code xmlith-saxon}, registered only when that module (and Saxon-HE) is on the class path - the CLI does not depend on
 * it, so without it the run fails with exit 6 (UNAVAILABLE). The provider chosen is the provider that runs: no fallback.
 * Inputs pass the native secure parser; the provider's fail-closed security policy applies; file output is staged and
 * published no-clobber (or replaced with {@code --overwrite}); provider memory is outside the native budget.
 */
final class XsltProviders {
    /** Provider names accepted by {@code --provider}, with the module each needs. */
    static final Map<String, String> MODULES = Map.of("jdk", "xmlith-jaxp (JDK XSLT 1.0 bridge)", "saxon",
            "xmlith-saxon and net.sf.saxon:Saxon-HE in lib/ (Saxon HE XSLT 3.0 bridge)");

    /** Runs one stylesheet over one input with STAGED publication (contract for the provider wiring). */
    interface XsltRunner {
        /** Returns the exit code; failures are thrown as {@link CliException}. */
        int run(Path stylesheet, Io.Input input, Io.Output output, io.github.xmlith.XmlLimits limits, Context ctx) throws CliException;
    }

    private final Map<String, XsltRunner> runners;

    XsltProviders(Map<String, XsltRunner> runners) {
        this.runners = Map.copyOf(runners);
    }

    /** The providers of this build: the JDK bridge, plus Saxon when its module is installed. */
    static XsltProviders standard() {
        java.util.Map<String, XsltRunner> m = new java.util.HashMap<>();
        m.put("jdk", new ProviderXslt("jdk", io.github.xmlith.jaxp.JdkProvider::create));
        try {
            Class<?> c = Class.forName("io.github.xmlith.saxon.SaxonProvider", false, XsltProviders.class.getClassLoader());
            java.lang.reflect.Method create = c.getMethod("create", io.github.xmlith.jaxp.ProviderPolicy.class);
            m.put("saxon", new ProviderXslt("saxon", policy -> {
                try {
                    return (io.github.xmlith.jaxp.XmlProvider) create.invoke(null, policy);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    if (e.getCause() instanceof RuntimeException r) {
                        throw r;
                    }
                    throw new IllegalStateException(e.getCause());
                } catch (ReflectiveOperationException | LinkageError e) {
                    throw new ProviderXslt.Unavailable("saxon", e);
                }
            }));
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
            // xmlith-saxon not installed: --provider saxon exits 6
        }
        return new XsltProviders(m);
    }

    Optional<XsltRunner> find(String provider) {
        return Optional.ofNullable(runners.get(provider));
    }
}
