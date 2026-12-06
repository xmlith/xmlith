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

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;

import io.github.xmlith.GzipLimits;
import io.github.xmlith.GzipStats;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;

/**
 * Input and output options shared by the commands: {@code --input} ({@code -} = standard input), {@code --gzip},
 * {@code --output} ({@code -} = standard output, the default), {@code --overwrite}, {@code --provisional},
 * {@code --staging-dir}, {@code --max-staged-bytes}. Paths go through {@link java.nio.file} only.
 */
final class Io {
    private Io() {
    }

    static final String STDIO = "-";

    static void inputOptions(Args.Spec s) {
        s.value("--input", "-i").value("--gzip").value("--max-gzip-ratio").value("--max-compressed-bytes");
    }

    static void outputOptions(Args.Spec s) {
        s.value("--output", "-o").flag("--overwrite").flag("--provisional").value("--staging-dir").value("--max-staged-bytes");
    }


    /** The input of a run. {@code path} is null for standard input. */
    static final class Input {
        final String name;
        final Path path;
        final boolean gzip;
        final GzipLimits gzipLimits;
        private final InputStream stdin;
        private XmlSource.Gzip lastGzip;

        private Input(String name, Path path, boolean gzip, GzipLimits gzipLimits, InputStream stdin) {
            this.name = name;
            this.path = path;
            this.gzip = gzip;
            this.gzipLimits = gzipLimits;
            this.stdin = stdin;
        }

        boolean isStdin() {
            return path == null;
        }

        /**
         * A source for the pipeline: a path source when reading a file (keeps the pipeline's input-identity checks:
         * output aliasing the input, input changed during the run), otherwise the (cancellable) standard input.
         */
        XmlSource pipelineSource(Cancellation c) {
            XmlSource raw = path != null ? XmlSource.path(path) : XmlSource.inputStream(c.wrap(stdin), false);
            return gzipped(raw);
        }

        /** A cancellable streaming source (validate, select, inspect: APIs without a RunControl). */
        XmlSource streamingSource(Cancellation c) throws CliException {
            InputStream in;
            if (path != null) {
                try {
                    in = Files.newInputStream(path);
                } catch (IOException e) {
                    throw CliException.of(readError(name, e));
                }
            } else {
                in = stdin;
            }
            return gzipped(XmlSource.inputStream(c.wrap(in), path != null));
        }

        /** Reads the whole (uncompressed) input into memory, bounded by {@code max} bytes. */
        byte[] readAll(Cancellation c, long max) throws CliException {
            try (InputStream in = path != null ? c.wrap(Files.newInputStream(path)) : c.wrap(stdin)) {
                byte[] b = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 16, max + 1));
                if (b.length > max) {
                    throw CliException.of(new XmlException(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds " + max + " bytes",
                            XmlLocation.UNKNOWN, max, null));
                }
                return b;
            } catch (IOException e) {
                if (c.cancelled()) {
                    throw CliException.of(Cancellation.cancelledException());
                }
                throw CliException.of(readError(name, e));
            }
        }

        private XmlSource gzipped(XmlSource raw) {
            if (!gzip) {
                return raw;
            }
            lastGzip = XmlSource.gzip(raw, gzipLimits);
            return lastGzip;
        }

        /** Gzip statistics of the last source created, or null. */
        GzipStats gzipStats() {
            return lastGzip == null ? null : lastGzip.stats();
        }
    }

    static Input input(Args.Parsed p, InputStream stdin) throws CliException {
        String in = p.get("--input");
        if (in == null) {
            throw CliException.usage("--input is required (a file, or - for standard input)");
        }
        String mode = Args.choice("--gzip", p.get("--gzip", "auto"), "auto", "yes", "no");
        GzipLimits gl = GzipLimits.secureDefaults();
        try {
            if (p.has("--max-gzip-ratio")) {
                gl = gl.withMaxExpansionRatio(Args.intValue("--max-gzip-ratio", p.get("--max-gzip-ratio")));
            }
            if (p.has("--max-compressed-bytes")) {
                gl = gl.withMaxCompressedBytes(Args.size("--max-compressed-bytes", p.get("--max-compressed-bytes")));
            }
        } catch (IllegalArgumentException e) {
            throw CliException.usage("invalid gzip limit: " + e.getMessage());
        }
        if (in.equals(STDIO)) {
            BufferedInputStream b = new BufferedInputStream(stdin, 64 * 1024);
            boolean gz = switch (mode) {
                case "yes" -> true;
                case "no" -> false;
                default -> peekGzip(b);
            };
            return new Input("<stdin>", null, gz, gl, b);
        }
        Path path = path("--input", in);
        if (!Files.exists(path)) {
            throw CliException.of(new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read input " + in + ": no such file",
                    XmlLocation.UNKNOWN));
        }
        if (!Files.isRegularFile(path)) {
            throw CliException.of(new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read input " + in + ": not a regular file",
                    XmlLocation.UNKNOWN));
        }
        boolean gz = switch (mode) {
            case "yes" -> true;
            case "no" -> false;
            default -> {
                try (InputStream s = Files.newInputStream(path)) {
                    yield isGzipMagic(s.readNBytes(2));
                } catch (IOException e) {
                    throw CliException.of(readError(in, e));
                }
            }
        };
        return new Input(in, path, gz, gl, null);
    }

    private static boolean peekGzip(BufferedInputStream b) throws CliException {
        try {
            b.mark(2);
            byte[] head = b.readNBytes(2);
            b.reset();
            return isGzipMagic(head);
        } catch (IOException e) {
            throw CliException.of(readError("<stdin>", e));
        }
    }

    private static boolean isGzipMagic(byte[] h) {
        return h.length == 2 && (h[0] & 0xff) == 0x1f && (h[1] & 0xff) == 0x8b;
    }

    static XmlException readError(String name, IOException e) {
        return new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read " + name + ": " + e.getClass().getSimpleName()
                + (e.getMessage() == null ? "" : " " + e.getMessage()), XmlLocation.UNKNOWN, -1, e);
    }


    /** The output of a run. {@code path} is null for standard output. */
    record Output(String name, Path path, boolean overwrite, boolean provisional, Path stagingDir, long maxStagedBytes) {
        boolean isStdout() {
            return path == null;
        }
    }

    static Output output(Args.Parsed p) throws CliException {
        String out = p.get("--output", STDIO);
        Path staging = p.has("--staging-dir") ? path("--staging-dir", p.get("--staging-dir")) : null;
        if (staging != null && !Files.isDirectory(staging)) {
            throw CliException.usage("--staging-dir must be an existing directory");
        }
        long maxStaged = p.has("--max-staged-bytes") ? positive("--max-staged-bytes", Args.size("--max-staged-bytes", p.get("--max-staged-bytes")))
                : 256L << 20;
        boolean overwrite = p.has("--overwrite");
        boolean provisional = p.has("--provisional");
        if (out.equals(STDIO)) {
            if (overwrite) {
                throw CliException.usage("--overwrite applies to a file --output, not standard output");
            }
            return new Output("<stdout>", null, false, provisional, staging, maxStaged);
        }
        Path path = path("--output", out);
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null && !Files.isDirectory(parent)) {
            throw CliException.of(new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot write " + out + ": the directory does not exist",
                    XmlLocation.UNKNOWN));
        }
        if (Files.isDirectory(path)) {
            throw CliException.of(new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot write " + out + ": it is a directory",
                    XmlLocation.UNKNOWN));
        }
        return new Output(out, path, overwrite, provisional, staging, maxStaged);
    }

    /**
     * Fast checks before any work (the publication enforces them again, atomically): no-clobber, and an output that is
     * the input file (also for gzip input, which the pipeline sees as a stream) is refused.
     */
    static void refuseExisting(Output o, Input in) throws CliException {
        refuseExisting(o, in, true);
    }

    static void refuseExisting(Output o, Input in, boolean replaceable) throws CliException {
        if (o.path() == null || !Files.exists(o.path())) {
            return;
        }
        try {
            if (in != null && in.path != null && Files.isSameFile(o.path(), in.path)) {
                throw CliException.of(new XmlException(XmlErrorCode.OUTPUT_ALIASES_INPUT, o.name() + " is the input file (or a link to it): "
                        + "write to another path", XmlLocation.UNKNOWN));
            }
        } catch (IOException e) {
            throw CliException.of(Io.readError(o.name(), e));
        }
        if (!o.overwrite() || !replaceable) {
            throw CliException.of(replaceable ? existsError(o.name()) : new XmlException(XmlErrorCode.OUTPUT_EXISTS, "output " + o.name()
                    + " exists; this output is published without replacement (no-clobber): remove it first", XmlLocation.UNKNOWN));
        }
    }

    static XmlException existsError(String name) {
        return new XmlException(XmlErrorCode.OUTPUT_EXISTS, "output " + name + " exists; use --overwrite to replace it", XmlLocation.UNKNOWN);
    }

    static Path path(String option, String v) throws CliException {
        if (v.isEmpty()) {
            throw CliException.usage(option + ": empty path");
        }
        try {
            return Paths.get(v);
        } catch (InvalidPathException e) {
            throw CliException.usage(option + ": invalid path");
        }
    }

    private static long positive(String option, long v) throws CliException {
        if (v <= 0) {
            throw CliException.usage(option + " must be positive");
        }
        return v;
    }


    static void limitOptions(Args.Spec s) {
        s.value("--limits").value("--max-input-bytes").value("--max-working-memory").value("--max-depth").value("--max-attributes")
                .value("--max-name-length").value("--max-attribute-value-bytes").value("--max-text-bytes").value("--max-distinct-names")
                .value("--max-output-bytes").value("--max-record-bytes");
    }

    /** Engine limits: the profile ({@code --limits secure|large-feed}, default secure) plus explicit overrides. */
    static XmlLimits limits(Args.Parsed p) throws CliException {
        String profile = Args.choice("--limits", p.get("--limits", "secure"), "secure", "large-feed");
        XmlLimits.Builder b = (profile.equals("large-feed") ? XmlLimits.largeFeed() : XmlLimits.secureDefaults()).toBuilder();
        try {
            if (p.has("--max-input-bytes")) {
                b.maxInputBytes(Args.size("--max-input-bytes", p.get("--max-input-bytes")));
            }
            if (p.has("--max-working-memory")) {
                b.maxWorkingMemoryBytes(Args.size("--max-working-memory", p.get("--max-working-memory")));
            }
            if (p.has("--max-depth")) {
                b.maxDepth(Args.intValue("--max-depth", p.get("--max-depth")));
            }
            if (p.has("--max-attributes")) {
                b.maxAttributes(Args.intValue("--max-attributes", p.get("--max-attributes")));
            }
            if (p.has("--max-name-length")) {
                b.maxNameLength(Args.intValue("--max-name-length", p.get("--max-name-length")));
            }
            if (p.has("--max-attribute-value-bytes")) {
                b.maxAttributeValueLength(intSize("--max-attribute-value-bytes", p));
            }
            if (p.has("--max-text-bytes")) {
                b.maxTextLength(intSize("--max-text-bytes", p));
            }
            if (p.has("--max-distinct-names")) {
                b.maxDistinctNames(Args.intValue("--max-distinct-names", p.get("--max-distinct-names")));
            }
            if (p.has("--max-output-bytes")) {
                b.maxOutputBytes(Args.size("--max-output-bytes", p.get("--max-output-bytes")));
            }
            if (p.has("--max-record-bytes")) {
                b.maxRecordBytes(Args.size("--max-record-bytes", p.get("--max-record-bytes")));
            }
            return b.build();
        } catch (IllegalArgumentException e) {
            throw CliException.usage("invalid limit: " + e.getMessage());
        }
    }

    private static int intSize(String option, Args.Parsed p) throws CliException {
        long v = Args.size(option, p.get(option));
        if (v > Integer.MAX_VALUE) {
            throw CliException.usage(option + ": at most " + Integer.MAX_VALUE + " bytes");
        }
        return (int) v;
    }
}
