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
import java.io.OutputStream;
import java.nio.file.Path;

import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.internal.Stage;

/**
 * Publication of data the CLI produces itself (query results), through the library's existing staging and
 * publication ({@code io.github.xmlith.pipeline.internal.Stage}): STAGED file = private staging file beside the
 * target, fsync, no-clobber hard-link publication (atomic rename with {@code --overwrite}); STAGED standard output =
 * bounded memory or a private file in {@code --staging-dir}, copied only on commit; PROVISIONAL = direct writes.
 * The same input-alias refusal as the pipeline applies. Output bytes are bounded by {@code maxOutputBytes}.
 *
 * <p>Uses the pipeline's internal staging class because no public API publishes non-transform output (reported as a
 * library request; this class is the only user).
 */
final class Publisher {
    private final Stage stage;
    private final OutputStream bounded;
    private boolean done;

    private Publisher(Stage stage, long maxBytes) {
        this.stage = stage;
        OutputStream s = stage.stream();
        this.bounded = new OutputStream() {
            long n;

            @Override
            public void write(int b) throws IOException {
                count(1);
                s.write(b);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                count(len);
                s.write(b, off, len);
            }

            @Override
            public void flush() throws IOException {
                s.flush();
            }

            private void count(int len) {
                if (n + len > maxBytes) {
                    throw new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, "output exceeds " + maxBytes + " bytes (--max-output-bytes)",
                            XmlLocation.UNKNOWN, maxBytes, null);
                }
                n += len;
            }
        };
    }

    static Publisher open(Io.Output out, Io.Input in, long maxOutputBytes, OutputStream stdout) throws CliException {
        Path srcPath = in.path;
        Object srcKey = srcPath == null ? null : Stage.fileKey(srcPath);
        try {
            Stage s;
            if (out.isStdout()) {
                s = out.provisional() ? Stage.directStream(stdout) : Stage.stagedStream(stdout, out.maxStagedBytes(), out.stagingDir());
            } else {
                if (!out.overwrite() && java.nio.file.Files.exists(out.path())) {
                    throw Io.existsError(out.name());
                }
                if (Stage.aliases(out.path(), srcKey, srcPath)) {
                    throw new XmlException(XmlErrorCode.OUTPUT_ALIASES_INPUT, out.name() + " is the input file (or a link to it): "
                            + "write to another path", XmlLocation.UNKNOWN);
                }
                s = out.provisional() ? Stage.directFile(out.path(), out.overwrite(), srcKey, srcPath)
                        : Stage.stagedFile(out.path(), out.overwrite(), srcKey, srcPath);
            }
            return new Publisher(s, maxOutputBytes);
        } catch (XmlException e) {
            throw CliException.of(e);
        }
    }

    OutputStream stream() {
        return bounded;
    }

    /** Publishes; returns the committed byte count. On failure everything is discarded and the failure thrown. */
    long commit() throws CliException {
        try {
            bounded.flush();
            stage.finished();
            long n = stage.commit();
            done = true;
            return n;
        } catch (XmlException e) {
            discard(e);
            throw CliException.of(e);
        } catch (IOException e) {
            XmlException x = new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot write output: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
            discard(x);
            throw CliException.of(x);
        }
    }

    /** Discards staged output (idempotent; never throws). */
    void discard(XmlException cause) {
        if (!done) {
            done = true;
            stage.discard(cause);
        }
    }
}
