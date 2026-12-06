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
package io.github.xmlith.binding.processor;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/** Compiles model sources in a fresh directory with the binding processor (test harness). */
final class Compile {
    record Result(boolean success, List<String> errors, List<String> warnings, Path classes, Path generated) {
        ClassLoader loader() throws IOException {
            return new URLClassLoader(new URL[] {classes.toUri().toURL()}, Compile.class.getClassLoader());
        }

        String source(String relative) throws IOException {
            return Files.readString(generated.resolve(relative));
        }

        List<String> generatedFiles() throws IOException {
            try (Stream<Path> s = Files.walk(generated)) {
                return s.filter(Files::isRegularFile).map(p -> generated.relativize(p).toString().replace('\\', '/')).sorted().toList();
            }
        }
    }

    private Compile() {
    }

    static Result run(Path dir, Map<String, String> sources) throws IOException {
        return run(dir, sources, List.of());
    }

    static Result run(Path dir, Map<String, String> sources, List<String> extraOptions) throws IOException {
        Path src = dir.resolve("src");
        Path classes = dir.resolve("classes");
        Path gen = dir.resolve("generated");
        Files.createDirectories(classes);
        Files.createDirectories(gen);
        List<Path> files = new ArrayList<>();
        for (Map.Entry<String, String> e : sources.entrySet()) {
            Path p = src.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
            files.add(p);
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> dc = new DiagnosticCollector<>();
        try (StandardJavaFileManager fm = javac.getStandardFileManager(dc, Locale.ROOT, null)) {
            List<String> opts = new ArrayList<>(List.of("-d", classes.toString(), "-s", gen.toString(), "-classpath",
                    System.getProperty("java.class.path"), "--release", "21", "-Xlint:all", "-Xlint:-processing"));
            opts.addAll(extraOptions);
            JavaCompiler.CompilationTask task = javac.getTask(null, fm, dc, opts, null, fm.getJavaFileObjectsFromPaths(files));
            task.setProcessors(List.of(new BindingProcessor()));
            boolean ok = task.call();
            List<String> errors = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            for (Diagnostic<? extends JavaFileObject> d : dc.getDiagnostics()) {
                String where = d.getSource() == null ? "" : Path.of(d.getSource().toUri()).getFileName() + ":" + d.getLineNumber() + ": ";
                String m = where + d.getMessage(Locale.ROOT);
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    errors.add(m);
                } else if (d.getKind() == Diagnostic.Kind.WARNING || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING) {
                    warnings.add(m);
                }
            }
            return new Result(ok, errors, warnings, classes, gen);
        }
    }
}
