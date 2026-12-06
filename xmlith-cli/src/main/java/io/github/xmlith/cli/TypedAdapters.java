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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.typed.TypedBatchSink;

/**
 * Explicit run-time discovery of the optional typed output adapters. This module never depends on {@code xmlith-arrow} or
 * {@code xmlith-parquet} (Maven Enforcer rule); an adapter is used only when its classes are on the classpath (for the
 * launcher: its jars copied into {@code lib/}). Each adapter is reached through its public factory
 * {@code <Sink>.file(Path, <Options>)} with {@code <Options>.defaults()} - the STAGED_DOCUMENT form (atomic, no-clobber
 * publication). A missing adapter, or an adapter jar without its own dependencies, is exit 6 (UNAVAILABLE) with the
 * module to install - never a linkage error or a fallback.
 */
final class TypedAdapters {
    /** One adapter: output format name, factory classes and the module that provides them. */
    record Adapter(String format, String sinkClass, String optionsClass, String module, String extension) {
    }

    static final Adapter ARROW = new Adapter("arrow", "io.github.xmlith.arrow.ArrowTypedSink", "io.github.xmlith.arrow.ArrowOptions",
            "xmlith-arrow (plus Apache Arrow 20.0.0 jars; JVM flag --add-opens=java.base/java.nio=ALL-UNNAMED)", ".arrow");
    static final Adapter PARQUET = new Adapter("parquet", "io.github.xmlith.parquet.ParquetTypedSink", "io.github.xmlith.parquet.ParquetOptions",
            "xmlith-parquet (experimental; plus its Hardwood jars; Hadoop-free)", ".parquet");

    private final Map<String, Adapter> adapters;
    private final ClassLoader loader;

    TypedAdapters(Map<String, Adapter> adapters, ClassLoader loader) {
        this.adapters = new LinkedHashMap<>(adapters);
        this.loader = loader;
    }

    static TypedAdapters standard() {
        Map<String, Adapter> m = new LinkedHashMap<>();
        m.put(ARROW.format(), ARROW);
        m.put(PARQUET.format(), PARQUET);
        return new TypedAdapters(m, TypedAdapters.class.getClassLoader());
    }

    boolean isTyped(String format) {
        return adapters.containsKey(format);
    }

    Adapter adapter(String format) {
        return adapters.get(format);
    }

    /** The adapter for {@code extension} (".arrow", ".parquet"), or null. */
    Adapter byExtension(String fileName) {
        for (Adapter a : adapters.values()) {
            if (fileName.endsWith(a.extension())) {
                return a;
            }
        }
        return null;
    }

    /** Whether the adapter's classes (and their dependencies) load. */
    boolean available(String format) {
        try {
            factory(adapters.get(format));
            return true;
        } catch (CliException e) {
            return false;
        }
    }

    /** Opens the adapter's STAGED_DOCUMENT file sink for {@code target}. */
    TypedBatchSink openFile(String format, Path target) throws CliException {
        Adapter a = adapters.get(format);
        Factory f = factory(a);
        try {
            Object options = f.defaults().invoke(null);
            Object sink = f.file().invoke(null, target, options);
            if (!(sink instanceof TypedBatchSink s)) {
                throw CliException.unavailable("ADAPTER_UNAVAILABLE", a.sinkClass() + ".file did not return a TypedBatchSink");
            }
            return s;
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause();
            if (c instanceof XmlException x) {
                throw CliException.of(x);
            }
            if (c instanceof IllegalArgumentException iae) {
                throw CliException.usage(format + ": " + iae.getMessage());
            }
            if (c instanceof LinkageError le) {
                throw missing(a, le);
            }
            throw CliException.internal(format + " adapter failed to open: " + c, c);
        } catch (IllegalAccessException e) {
            throw CliException.internal(format + " adapter factory not accessible", e);
        } catch (LinkageError e) {
            throw missing(a, e);
        }
    }

    private record Factory(Method file, Method defaults) {
    }

    private Factory factory(Adapter a) throws CliException {
        try {
            Class<?> sink = Class.forName(a.sinkClass(), true, loader);
            Class<?> opts = Class.forName(a.optionsClass(), true, loader);
            if (!TypedBatchSink.class.isAssignableFrom(sink)) {
                throw CliException.unavailable("ADAPTER_UNAVAILABLE", a.sinkClass() + " is not a TypedBatchSink");
            }
            Method file = sink.getMethod("file", Path.class, opts);
            Method defaults = opts.getMethod("defaults");
            if (!Modifier.isStatic(file.getModifiers()) || !Modifier.isStatic(defaults.getModifiers())) {
                throw CliException.unavailable("ADAPTER_UNAVAILABLE", a.sinkClass() + " has no static file(Path, options) factory");
            }
            return new Factory(file, defaults);
        } catch (ClassNotFoundException | LinkageError e) {
            throw missing(a, e);
        } catch (NoSuchMethodException e) {
            throw CliException.unavailable("ADAPTER_UNAVAILABLE", "incompatible " + a.format() + " adapter on the classpath: " + e.getMessage());
        }
    }

    private static CliException missing(Adapter a, Throwable e) {
        String what = e instanceof ClassNotFoundException ? "not found: " + e.getMessage()
                : "its dependencies are incomplete (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
        return CliException.unavailable("ADAPTER_UNAVAILABLE", "typed output '" + a.format() + "' needs the optional adapter module "
                + a.module() + " on the classpath (copy its jars into the launcher's lib directory); " + what);
    }
}
