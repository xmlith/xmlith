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
import java.util.function.Function;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.TransformResult;
import io.github.xmlith.jaxp.XmlProvider;

/** {@code transform --xslt}: one stylesheet over one input through an explicitly chosen provider bridge. */
final class ProviderXslt implements XsltProviders.XsltRunner {
    /** The provider module is present but cannot be loaded (e.g. Saxon-HE missing from lib/). */
    static final class Unavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String provider;

        Unavailable(String provider, Throwable cause) {
            super(cause);
            this.provider = provider;
        }
    }

    private final String name;
    private final Function<ProviderPolicy, XmlProvider> factory;

    ProviderXslt(String name, Function<ProviderPolicy, XmlProvider> factory) {
        this.name = name;
        this.factory = factory;
    }

    @Override
    public int run(Path stylesheet, Io.Input in, Io.Output out, XmlLimits limits, Context ctx) throws CliException {
        if (out.provisional()) {
            throw CliException.usage("--provisional does not apply to --xslt: provider output is always staged and published at the end");
        }
        Params params = Params.none();
        for (String kv : ctx.xsltParams) {
            int eq = kv.indexOf('=');
            if (eq <= 0) {
                throw CliException.usage("--param needs NAME=VALUE, got '" + kv + "'");
            }
            params = params.with(kv.substring(0, eq), kv.substring(eq + 1));
        }
        Io.refuseExisting(out, in);
        try {
            if (out.path() != null && java.nio.file.Files.exists(out.path()) && java.nio.file.Files.isSameFile(out.path(), stylesheet)) {
                throw CliException.of(new XmlException(io.github.xmlith.XmlErrorCode.OUTPUT_ALIASES_INPUT, out.name()
                        + " is the stylesheet (or a link to it): write to another path", io.github.xmlith.XmlLocation.UNKNOWN));
            }
        } catch (java.io.IOException e) {
            throw CliException.io("cannot compare the output with the stylesheet", e);
        }
        XmlProvider provider;
        try {
            // --max-output-bytes bounds the provider's staged output too (never silently a different limit)
            ProviderPolicy.Builder pb = ProviderPolicy.builder().inputLimits(limits).maxOutputBytes(limits.maxOutputBytes());
            if (ctx.stylesheetRoot != null) {
                try {
                    pb.stylesheetModules(ctx.stylesheetRoot);
                } catch (IllegalArgumentException e) {
                    throw CliException.usage("--stylesheet-root: " + e.getMessage());
                }
            }
            provider = factory.apply(pb.build());
        } catch (Unavailable | LinkageError e) {
            throw CliException.unavailable("PROVIDER_UNAVAILABLE", "--provider " + name + " cannot be loaded (" + e.getClass().getSimpleName()
                    + "): install " + XsltProviders.MODULES.get(name));
        } catch (ProviderException e) {
            throw CliException.provider(e);
        }
        try {
            ctx.cancel.check();
            CompiledStylesheet compiled = provider.compileStylesheet(XmlSource.path(stylesheet));
            ProviderDocument doc = provider.load(in.streamingSource(ctx.cancel)); // input reading is cancellable
            ctx.cancel.check(); // last point before the provider run, which is not interruptible (its file output is staged)
            OutputTarget target = out.path() == null ? OutputTarget.stream(ctx.stdout) : OutputTarget.file(out.path(), out.overwrite());
            TransformResult r = compiled.transform(doc, params, target);
            ctx.diag.result("COMMITTED", ExitCodes.OK, new Json().put("source", in.name).put("output", out.name()).put("provider",
                    provider.capabilities().name()).put("execution", "materialized provider").put("bytesWritten", r.bytesWritten()),
                    in.name + ": XSLT by " + provider.capabilities().name() + " (materialized provider execution), " + r.bytesWritten()
                            + " bytes", false);
            return ExitCodes.OK;
        } catch (ProviderException e) {
            throw CliException.provider(e);
        } catch (XmlException e) {
            throw CliException.of(e);
        }
    }
}
