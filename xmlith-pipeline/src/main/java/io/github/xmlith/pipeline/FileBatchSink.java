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
package io.github.xmlith.pipeline;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.RunLock;
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.transform.OutputShape;

/**
 * The built-in idempotent batch sink: a directory of immutable part files
 * {@code part-00000042.<ext>}, each streamed into a private staging file and published with the STAGED no-clobber
 * primitive (fsync, {@code link(2)}, directory fsync). A part that already exists is accepted as committed only if its
 * content digest is identical (deterministic replay); otherwise {@code CHECKPOINT_MISMATCH}. {@link #complete} verifies
 * every part against the committed digest chain and then streams {@code _MANIFEST.json} (one part per line, bounded
 * memory) and publishes it atomically; consumers trust only a directory with that manifest. The manifest binds the run
 * id and run identity; {@link #completed} reads it with bounded line lengths and verifies run, identity, counts, part
 * names, digests and chain. The directory is owned exclusively for the run through a stable lock file
 * ({@code .xmlengine.lock}, never deleted). Durable output is never overwritten or recreated: a missing or changed part
 * fails the run.
 */
public final class FileBatchSink implements BatchSink {
    public static final String MANIFEST = "_MANIFEST.json";
    static final int MANIFEST_VERSION = 2;
    private static final int MAX_LINE = 1024;
    private final Path dir;
    private final String ext;
    private Run run;
    private RunLock lock;
    private Stage staged;
    private long stagedIndex = -1;
    private long staleCleaned;

    public FileBatchSink(Path directory, String extension) {
        this.dir = Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize();
        this.ext = Objects.requireNonNull(extension, "extension");
        if (!ext.matches("[a-z0-9]{1,8}")) {
            throw new IllegalArgumentException("extension must be 1-8 lowercase letters or digits");
        }
    }

    public Path directory() {
        return dir;
    }

    public Path part(long index) {
        return dir.resolve(String.format("part-%08d.%s", index, ext));
    }

    /** Stale staging files of crashed runs removed by {@link #open}. */
    public long staleCleaned() {
        return staleCleaned;
    }

    @Override
    public Guarantee guarantee() {
        return Guarantee.IDEMPOTENT;
    }

    @Override
    public String identity() {
        return "file-batches:v2:" + dir + ":" + ext;
    }

    @Override
    public void open(OutputShape shape, Run run) {
        this.run = Objects.requireNonNull(run, "run");
        lock = RunLock.acquire(dir, "batch output directory");
        try {
            if (Files.exists(dir.resolve(MANIFEST)) && !run.resumed()) {
                throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, dir + " already holds a complete batch output (" + MANIFEST + ")",
                        XmlLocation.UNKNOWN);
            }
            if (!run.resumed()) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "part-*." + ext)) {
                    if (ds.iterator().hasNext()) {
                        throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, dir + " holds parts of another run without a checkpoint",
                                XmlLocation.UNKNOWN);
                    }
                }
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, ".part-*.staging")) {
                for (Path p : ds) {
                    Files.deleteIfExists(p); // we own the directory: no other run is staging here
                    staleCleaned++;
                }
            }
        } catch (IOException e) {
            close();
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot prepare " + dir + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1,
                    e);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    @Override
    public OutputStream begin(BatchId id) {
        if (staged != null) {
            throw new IllegalStateException("batch " + stagedIndex + " is still staged");
        }
        staged = Stage.stagedFile(part(id.index()), false, null, null);
        stagedIndex = id.index();
        return staged.stream();
    }

    @Override
    public void commit(BatchId id, long length, String sha256) {
        if (staged == null || stagedIndex != id.index()) {
            throw new IllegalStateException("batch " + id.index() + " was not staged");
        }
        Stage s = staged;
        staged = null;
        Path target = part(id.index());
        if (Files.exists(target)) {
            s.discard(null);
            if (committed(id, sha256) == Committed.YES) {
                return; // idempotent re-commit of identical content
            }
            throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, target + " exists with different content", XmlLocation.UNKNOWN);
        }
        try {
            Checkpoint.point("part-staged");
            s.commit();
        } catch (XmlException e) {
            s.discard(e);
            throw e;
        }
        Checkpoint.point("part-published");
    }

    @Override
    public void discard(BatchId id) {
        if (staged != null) {
            Stage s = staged;
            staged = null;
            try {
                s.discard(null);
            } catch (RuntimeException ignored) {
                // a private staging name; removed by the next open
            }
        }
    }

    @Override
    public Committed committed(BatchId id, String sha256) {
        Path p = part(id.index());
        if (!Files.exists(p)) {
            return Committed.NO;
        }
        String d = digest(p);
        if (d.equals(sha256)) {
            return Committed.YES;
        }
        throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, p + " exists with content that differs from the replayed batch",
                XmlLocation.UNKNOWN);
    }

    @Override
    public void complete(long batches, long records, String chainSha256) {
        String chain = "";
        for (long i = 0; i < batches; i++) {
            Path p = part(i);
            if (!Files.exists(p)) {
                throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "missing committed part " + p, XmlLocation.UNKNOWN);
            }
            chain = chain(chain, digest(p));
        }
        if (!chain.equals(chainSha256)) {
            throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "the published parts do not match the committed batches",
                    XmlLocation.UNKNOWN);
        }
        long n = countParts();
        if (n != batches) {
            throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, dir + " holds " + n + " parts, " + batches + " were committed",
                    XmlLocation.UNKNOWN);
        }
        Checkpoint.point("before-complete");
        Stage s = Stage.stagedFile(dir.resolve(MANIFEST), false, null, null);
        try {
            // streamed: one line per part, constant memory whatever the number of batches; digests read again
            Writer w = new java.io.OutputStreamWriter(s.stream(), StandardCharsets.UTF_8);
            w.write(header(batches, records));
            String c = "";
            for (long i = 0; i < batches; i++) {
                String d = digest(part(i));
                c = chain(c, d);
                w.write(partLine(i, d, i + 1 < batches));
            }
            if (!c.equals(chainSha256)) {
                throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "a part changed while the manifest was written", XmlLocation.UNKNOWN);
            }
            w.write("],\"chain\":\"" + c + "\"}\n");
            w.flush();
            Checkpoint.point("complete-staged");
            s.commit();
        } catch (IOException e) {
            XmlException x = new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot write the manifest: " + e.getMessage(),
                    XmlLocation.UNKNOWN, -1, e);
            s.discard(x);
            throw x;
        } catch (XmlException e) {
            s.discard(e);
            throw e;
        }
        Checkpoint.point("after-complete");
    }

    private String header(long batches, long records) {
        StringBuilder b = new StringBuilder("{\"format\":\"xmlengine-batches\",\"version\":").append(MANIFEST_VERSION)
                .append(",\"status\":\"COMPLETE\",\"run\":\"").append(run.runId()).append("\",\"identity\":\"").append(run.identity())
                .append("\",\"batches\":").append(batches).append(",\"records\":").append(records).append(",\"parts\":[\n");
        return b.toString();
    }

    private String partLine(long i, String digest, boolean more) {
        return "{\"name\":\"" + part(i).getFileName() + "\",\"sha256\":\"" + digest + "\"}" + (more ? "," : "") + "\n";
    }

    @Override
    public Committed completed(long batches, long records, String chainSha256) {
        Path m = dir.resolve(MANIFEST);
        if (!Files.exists(m)) {
            return Committed.NO;
        }
        try (InputStream in = Files.newInputStream(m); BufferedReader r = new BufferedReader(new InputStreamReader(in,
                StandardCharsets.UTF_8.newDecoder()), 4096)) {
            if (!header(batches, records).equals(line(r) + "\n")) {
                throw mismatch(m + " belongs to another run or to different batches");
            }
            String c = "";
            for (long i = 0; i < batches; i++) {
                String l = line(r) + "\n";
                String prefix = "{\"name\":\"" + part(i).getFileName() + "\",\"sha256\":\"";
                if (!l.startsWith(prefix) || l.length() < prefix.length() + 64) {
                    throw mismatch(m + " lists unexpected parts");
                }
                String d = l.substring(prefix.length(), prefix.length() + 64);
                if (!l.equals(partLine(i, d, i + 1 < batches)) || !d.matches("[0-9a-f]{64}")) {
                    throw mismatch(m + " lists unexpected parts");
                }
                c = chain(c, d);
            }
            if (!c.equals(chainSha256) || !("],\"chain\":\"" + c + "\"}").equals(line(r)) || r.read() != -1) {
                throw mismatch(m + " does not describe the committed batches");
            }
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot read " + m + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
        if (countParts() != batches) {
            throw mismatch(dir + " holds parts that the manifest does not list");
        }
        return Committed.YES;
    }

    /** One line of at most {@value #MAX_LINE} characters (without its terminator); longer or missing lines are corrupt. */
    private static String line(Reader r) throws IOException {
        StringBuilder b = new StringBuilder(128);
        int c;
        while ((c = r.read()) != -1 && c != '\n') {
            if (b.length() == MAX_LINE) {
                throw mismatch("the manifest holds an over-long line");
            }
            b.append((char) c);
        }
        if (c == -1) {
            throw mismatch("the manifest is truncated");
        }
        return b.toString();
    }

    private long countParts() {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "part-*." + ext)) {
            long n = 0;
            for (Path ignored : ds) {
                n++;
            }
            return n;
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    private static XmlException mismatch(String m) {
        return new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, m, XmlLocation.UNKNOWN);
    }

    @Override
    public void abort(XmlException cause) {
        discard(null); // committed parts stay
    }

    @Override
    public void close() {
        discard(null);
        if (lock != null) {
            lock.close();
            lock = null;
        }
    }

    /** chain_i = SHA-256(chain_{i-1} | part digest_i) as hex (the empty string before the first part). */
    public static String chain(String prev, String partSha256) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((prev + "|" + partSha256).getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String digest(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) {
                md.update(b, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot read " + p + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
