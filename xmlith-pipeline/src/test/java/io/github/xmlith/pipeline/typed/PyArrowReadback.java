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
package io.github.xmlith.pipeline.typed;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;

/**
 * Independent readback through pinned pyarrow 26.0.1 in Docker ({@code tools/pyarrow-readback}, image
 * {@code xmlith-pyarrow-readback:26.0.1}): returns the canonical typed lines ({@link TypedDigest} encoding) of an Arrow
 * IPC file ({@code .arrow}), stream ({@code .arrows}) or Parquet file. Without Docker the calling test is skipped unless
 * {@code -Dxmlith.pyarrow=required} (the consolidated closure), which makes it fail instead.
 */
public final class PyArrowReadback {
    public static final String IMAGE = "xmlith-pyarrow-readback:26.0.1";

    private PyArrowReadback() {
    }

    /** The result: the header line ({@code # rows=... schema=...}) and the row lines. */
    public record Result(String header, List<String> rows) {
        public String text() {
            StringBuilder b = new StringBuilder();
            rows.forEach(r -> b.append(r).append('\n'));
            return b.toString();
        }
    }

    public static Result read(Path file) throws IOException, InterruptedException {
        ensureImage();
        Path f = file.toAbsolutePath();
        Process p = new ProcessBuilder("docker", "run", "--rm", "--network", "none", "-v", f.getParent() + ":/data:ro", IMAGE,
                "/data/" + f.getFileName()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(300, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new IllegalStateException("pyarrow readback failed: " + out);
        }
        List<String> lines = new ArrayList<>(out.lines().toList());
        String header = lines.remove(0);
        if (!header.startsWith("# rows=")) {
            throw new IllegalStateException("unexpected pyarrow output: " + out);
        }
        return new Result(header, lines);
    }

    private static boolean ready;

    private static synchronized void ensureImage() throws IOException, InterruptedException {
        if (ready) {
            return;
        }
        boolean required = "required".equals(System.getProperty("xmlith.pyarrow"));
        if (!run("docker", "version")) {
            if (required) {
                throw new IllegalStateException("Docker is required for the independent pyarrow readback");
            }
            Assumptions.abort("Docker unavailable: independent pyarrow readback skipped (-Dxmlith.pyarrow=required to fail)");
        }
        if (!run("docker", "image", "inspect", IMAGE)) {
            Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
            while (dir != null && !Files.isDirectory(dir.resolve("tools/pyarrow-readback"))) {
                dir = dir.getParent();
            }
            if (dir == null || !run("docker", "build", "-q", "-t", IMAGE, dir.resolve("tools/pyarrow-readback").toString())) {
                throw new IllegalStateException("cannot build " + IMAGE);
            }
        }
        ready = true;
    }

    /** True when the command ran and exited 0; false when it failed, timed out or the program does not exist. */
    static boolean run(String... cmd) throws InterruptedException {
        Process p;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) { // no such program (e.g. the Linux verification container has no docker binary)
            return false;
        }
        return p.waitFor(600, TimeUnit.SECONDS) && p.exitValue() == 0;
    }
}
