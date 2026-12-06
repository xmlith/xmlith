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
package io.github.xmlith.arrow;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.OutOfMemoryException;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.dictionary.DictionaryProvider;
import org.apache.arrow.vector.ipc.ArrowFileReader;
import org.apache.arrow.vector.ipc.ArrowFileWriter;
import org.apache.arrow.vector.ipc.ArrowStreamWriter;
import org.apache.arrow.vector.ipc.ArrowWriter;
import org.apache.arrow.vector.types.pojo.Schema;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.FileBatchSink;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.RunLock;
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;

/**
 * Apache Arrow IPC destination of typed batches (SPI). One Arrow record batch per engine chunk,
 * written from a reused {@link VectorSchemaRoot} that is cleared after every write; the column mapping is
 * {@link ArrowSchemas}. Every sink owns one off-heap {@link RootAllocator} limited by
 * {@link ArrowOptions#allocatorLimit()}; Arrow's {@code OutOfMemoryException} is reported as
 * {@code WORKING_MEMORY_LIMIT}. Three forms:
 * <ul>
 * <li>{@link #file(Path, ArrowOptions)} - Arrow IPC <b>file</b>, capability STAGED_DOCUMENT: written into a private
 * staging file beside the target and published no-clobber ({@code link(2)}) only on {@code commit}, i.e. after the
 * whole document was parsed and validated; discarded on failure (nothing published).</li>
 * <li>{@link #stream(OutputStream, ArrowOptions)} - Arrow IPC <b>stream</b>, capability PROVISIONAL: record batches
 * leave as they are written and are flushed after each batch. <b>Not atomic</b>: a failure leaves the batches already
 * written in the caller's stream, without an end-of-stream marker; only the run report says whether it completed.
 * The caller's stream is flushed, never closed.</li>
 * <li>{@link #batches(Path, ArrowOptions)} - capabilities DURABLE_BATCHES + IDEMPOTENT: one immutable IPC file per
 * group ({@code part-%08d.arrow}), staged and published no-clobber, never appended to or overwritten; the directory is
 * owned exclusively ({@link RunLock}) for the run; {@code complete} verifies every part and publishes a bounded,
 * streamed {@value #MANIFEST}. Reconciliation is by content: {@link #committed} reads the part back with Arrow Java,
 * recomputes the canonical typed digest of its rows and answers YES, NO (absent) or fails with
 * {@code CHECKPOINT_MISMATCH} (different, unreadable or differently typed content).</li>
 * </ul>
 * A sink serves one run (the engine closes it); {@link #close()} is idempotent and releases the allocator. Allocator
 * accounting ({@link #peakAllocatedBytes()}, {@link #leakedBytes()}) stays readable after close.
 */
public final class ArrowTypedSink implements TypedBatchSink {
    /** Manifest of a complete part directory. */
    public static final String MANIFEST = "_MANIFEST.json";
    /** Manifest format name and version. */
    public static final String MANIFEST_FORMAT = "xmlith-arrow-batches";
    public static final int MANIFEST_VERSION = 1;
    private static final int MAX_LINE = 1024;

    private enum Form { FILE, STREAM, BATCHES }

    private final Form form;
    private final Path path;
    private final OutputStream dest;
    private final ArrowOptions options;
    private RootAllocator allocator;
    private VectorSchemaRoot root;
    private ChunkFiller filler;
    private Schema arrowSchema;
    private BatchSchema schema;
    private BatchSink.Run run;
    private RunLock lock;
    private Stage stage;
    private StreamChannel channel;
    private ArrowWriter writer;
    private boolean ended;
    private boolean streamUsed;
    private long stagedIndex = -1;
    private long recordBatches;
    private long staleCleaned;
    private long peak;
    private long leaked;
    private boolean closed;

    private ArrowTypedSink(Form form, Path path, OutputStream dest, ArrowOptions options) {
        this.form = form;
        this.path = path;
        this.dest = dest;
        this.options = Objects.requireNonNull(options, "options");
    }

    /** Arrow IPC file at {@code target}, published atomically and without replacement (STAGED_DOCUMENT). */
    public static ArrowTypedSink file(Path target, ArrowOptions options) {
        return new ArrowTypedSink(Form.FILE, Objects.requireNonNull(target, "target").toAbsolutePath().normalize(), null, options);
    }

    /** Arrow IPC stream into {@code out} (PROVISIONAL: not atomic; the stream is flushed, never closed). */
    public static ArrowTypedSink stream(OutputStream out, ArrowOptions options) {
        return new ArrowTypedSink(Form.STREAM, null, Objects.requireNonNull(out, "out"), options);
    }

    /** Durable idempotent directory of immutable IPC part files plus a verified manifest (BATCH). */
    public static ArrowTypedSink batches(Path directory, ArrowOptions options) {
        return new ArrowTypedSink(Form.BATCHES, Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize(), null, options);
    }

    @Override
    public Set<Capability> capabilities() {
        return switch (form) {
            case FILE -> EnumSet.of(Capability.STAGED_DOCUMENT);
            case STREAM -> EnumSet.of(Capability.PROVISIONAL);
            case BATCHES -> EnumSet.of(Capability.DURABLE_BATCHES, Capability.IDEMPOTENT);
        };
    }

    @Override
    public String identity() {
        return switch (form) {
            case FILE -> "arrow-file:v1:" + path + ":" + options.ipcIdentity();
            case STREAM -> "arrow-stream:v1:" + options.ipcIdentity();
            case BATCHES -> "arrow-batches:v1:" + path + ":" + options.ipcIdentity();
        };
    }

    /** Part file of group {@code index} (BATCH form). */
    public Path part(long index) {
        if (form != Form.BATCHES) {
            throw new IllegalStateException("not a part directory sink");
        }
        return path.resolve(String.format(Locale.ROOT, "part-%08d.arrow", index));
    }

    public ArrowOptions options() {
        return options;
    }

    /** Peak bytes held by the sink's Arrow allocator (writing and readback); valid after {@link #close()}. */
    public long peakAllocatedBytes() {
        return allocator != null && !closed ? allocator.getPeakMemoryAllocation() : peak;
    }

    /** Bytes currently held by the sink's Arrow allocator (0 between chunks and after close). */
    public long allocatedBytes() {
        return allocator != null && !closed ? allocator.getAllocatedMemory() : 0;
    }

    /** Bytes still allocated when the allocator was closed (a leak; expected 0). */
    public long leakedBytes() {
        return leaked;
    }

    /** Arrow record batches written by this sink. */
    public long recordBatches() {
        return recordBatches;
    }

    /** Stale staging files of crashed runs removed by {@code open} (BATCH form). */
    public long staleCleaned() {
        return staleCleaned;
    }


    @Override
    public void open(BatchSchema s, BatchSink.Run r) {
        if (closed || allocator != null) {
            throw new IllegalStateException("an ArrowTypedSink serves one run");
        }
        this.schema = Objects.requireNonNull(s, "schema");
        this.run = Objects.requireNonNull(r, "run");
        this.arrowSchema = ArrowSchemas.toArrow(s);
        if (form == Form.FILE && Files.exists(path)) {
            throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, path + " exists (not replaced)", XmlLocation.UNKNOWN);
        }
        if (form == Form.BATCHES) {
            lock = RunLock.acquire(path, "Arrow batch output directory");
            try {
                prepareDirectory(r);
            } catch (RuntimeException e) {
                lock.close();
                lock = null;
                throw e;
            }
        }
        allocator = new RootAllocator(options.allocatorLimit());
        root = VectorSchemaRoot.create(arrowSchema, allocator);
        filler = new ChunkFiller(s, root);
    }

    private void prepareDirectory(BatchSink.Run r) {
        try {
            if (Files.exists(path.resolve(MANIFEST)) && !r.resumed()) {
                throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, path + " already holds a complete batch output (" + MANIFEST + ")",
                        XmlLocation.UNKNOWN);
            }
            if (!r.resumed() && countParts() > 0) {
                throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, path + " holds parts of another run without a checkpoint", XmlLocation.UNKNOWN);
            }
            // we own the directory: no other run is staging here; leftovers are crashed runs' private staging files
            for (String glob : new String[] {".part-*.staging", "." + MANIFEST + ".*.staging"}) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(path, glob)) {
                    for (Path p : ds) {
                        Files.deleteIfExists(p);
                        staleCleaned++;
                    }
                }
            }
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot prepare " + path + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    @Override
    public void beginBatch(BatchSink.BatchId id) {
        requireOpen();
        if (writer != null) {
            throw new IllegalStateException("group " + stagedIndex + " is still open");
        }
        if (form == Form.STREAM && streamUsed) {
            throw new IllegalStateException("an Arrow IPC stream sink holds exactly one group (the document)");
        }
        try {
            switch (form) {
                case FILE -> {
                    stage = Stage.stagedFile(path, false, null, null);
                    channel = new StreamChannel(stage.stream());
                    writer = new ArrowFileWriter(root, new DictionaryProvider.MapDictionaryProvider(), channel, options.ipc());
                }
                case BATCHES -> {
                    stage = Stage.stagedFile(part(id.index()), false, null, null);
                    channel = new StreamChannel(stage.stream());
                    writer = new ArrowFileWriter(root, new DictionaryProvider.MapDictionaryProvider(), channel, options.ipc());
                }
                case STREAM -> {
                    streamUsed = true;
                    channel = new StreamChannel(dest);
                    writer = new ArrowStreamWriter(root, new DictionaryProvider.MapDictionaryProvider(), channel, options.ipc());
                }
            }
            stagedIndex = id.index();
            ended = false;
            writer.start();
            if (form == Form.STREAM) {
                channel.flush();
            }
        } catch (IOException e) {
            discard(id);
            throw io("cannot start the Arrow IPC output", e);
        } catch (RuntimeException e) {
            discard(id);
            throw e;
        }
    }

    @Override
    public void accept(TypedBatch chunk) {
        if (writer == null) {
            throw new IllegalStateException("no open group");
        }
        if (chunk.rows() == 0) {
            return;
        }
        try {
            filler.fill(chunk);
            writer.writeBatch();
            recordBatches++;
            if (form == Form.STREAM) {
                channel.flush(); // provisional: the rows leave now
            }
        } catch (OutOfMemoryException e) {
            throw memory("writing a record batch of " + chunk.rows() + " rows", e);
        } catch (IOException e) {
            throw io("cannot write an Arrow record batch", e);
        } finally {
            root.clear(); // buffers of this chunk released whatever happened
        }
    }

    @Override
    public void prepare(BatchSink.BatchId id) {
        if (writer == null) {
            throw new IllegalStateException("no open group");
        }
        try {
            writer.end(); // file footer / end-of-stream marker
            ended = true;
            channel.flush();
        } catch (IOException e) {
            throw io("cannot finish the Arrow IPC output", e);
        }
    }

    @Override
    public void commit(BatchSink.BatchId id, long logicalBytes, String sha256) {
        if (writer == null) {
            throw new IllegalStateException("no open group");
        }
        if (!ended) {
            prepare(id);
        }
        writer = null; // ended: nothing more to write; the channel adapter never closes the stream
        channel = null;
        switch (form) {
            case STREAM -> {
            }
            case FILE -> {
                Stage s = stage;
                stage = null;
                publish(s);
            }
            case BATCHES -> {
                Stage s = stage;
                stage = null;
                Path target = part(id.index());
                if (Files.exists(target)) {
                    s.discard(null);
                    if (committed(id, sha256) == BatchSink.Committed.YES) {
                        return; // idempotent re-commit of identical content
                    }
                    throw mismatch(target + " exists with different content");
                }
                Checkpoint.point("part-staged");
                publish(s);
                Checkpoint.point("part-published");
            }
        }
    }

    private static void publish(Stage s) {
        try {
            s.commit();
        } catch (XmlException e) {
            s.discard(e);
            throw e;
        } catch (RuntimeException e) {
            s.discard(null);
            throw e;
        }
    }

    @Override
    public void discard(BatchSink.BatchId id) {
        // never writes an end marker or footer: a partial stream must not look complete
        writer = null;
        channel = null;
        ended = false;
        if (root != null) {
            try {
                root.clear();
            } catch (RuntimeException ignored) {
                // buffers are released when the allocator closes
            }
        }
        if (stage != null) {
            Stage s = stage;
            stage = null;
            try {
                s.discard(null);
            } catch (RuntimeException ignored) {
                // a private staging name; removed by the next open of a part directory
            }
        }
    }

    @Override
    public void abort(XmlException cause) {
        discard(null);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        discard(null);
        closed = true;
        if (root != null) {
            try {
                root.close();
            } catch (RuntimeException ignored) {
                // released with the allocator
            }
        }
        if (allocator != null) {
            peak = allocator.getPeakMemoryAllocation();
            leaked += allocator.getAllocatedMemory();
            try {
                allocator.close();
            } catch (RuntimeException ignored) {
                // a leak: recorded in leakedBytes()
            }
        }
        if (lock != null) {
            lock.close();
            lock = null;
        }
    }

    private void requireOpen() {
        if (allocator == null || closed) {
            throw new IllegalStateException("the sink is not open");
        }
    }


    /** A published part read back: file digest, canonical typed digest, rows, whether its Arrow schema is the mapping's. */
    record PartInfo(String fileSha256, String typedSha256, long rows, boolean schemaMatches) {
    }

    @Override
    public BatchSink.Committed committed(BatchSink.BatchId id, String sha256) {
        if (form != Form.BATCHES) {
            return BatchSink.Committed.UNKNOWN;
        }
        requireOpen();
        Path p = part(id.index());
        if (!Files.exists(p)) {
            return BatchSink.Committed.NO;
        }
        PartInfo info = inspect(p);
        if (!info.schemaMatches()) {
            throw mismatch(p + " holds another Arrow schema than this mapping");
        }
        if (info.typedSha256().equals(sha256)) {
            if (info.rows() != id.rows()) {
                throw mismatch(p + " holds " + info.rows() + " rows but the batch has " + id.rows());
            }
            return BatchSink.Committed.YES;
        }
        throw mismatch(p + " exists with content that differs from the replayed batch");
    }

    /** Reads a part back with Arrow Java (bounded: one record batch at a time, charged to the sink's allocator). */
    PartInfo inspect(Path p) {
        String fileSha = fileSha256(p);
        BufferAllocator child = allocator.newChildAllocator("readback " + p.getFileName(), 0, allocator.getLimit());
        try {
            ArrowTypedReader.Summary s;
            try (FileChannel ch = FileChannel.open(p, StandardOpenOption.READ); ArrowFileReader r = new ArrowFileReader(ch, child)) {
                s = ArrowTypedReader.read(r, null);
            }
            return new PartInfo(fileSha, s.typedSha256(), s.rows(), s.schema().equals(arrowSchema));
        } catch (OutOfMemoryException e) {
            throw memory("reading back " + p, e);
        } catch (NoSuchFileException e) {
            throw mismatch(p + " disappeared while it was verified");
        } catch (IOException | RuntimeException e) {
            // truncated, tampered or foreign content: never accepted as the committed batch
            XmlException x = new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, p + " is not a readable Arrow IPC part of this run: " + e,
                    XmlLocation.UNKNOWN, -1, e);
            throw x;
        } finally {
            long left = child.getAllocatedMemory();
            if (left != 0) {
                leaked += left;
            }
            try {
                child.close();
            } catch (RuntimeException ignored) {
                // recorded in leakedBytes(); never replaces the verification outcome
            }
        }
    }

    @Override
    public void complete(long batches, long records, String chainSha256) {
        requireOpen();
        Checkpoint.point("before-complete");
        Stage s = Stage.stagedFile(path.resolve(MANIFEST), false, null, null);
        try {
            // streamed: one line per part (constant memory whatever the number of parts); every part read back
            Writer w = new OutputStreamWriter(s.stream(), StandardCharsets.UTF_8);
            w.write(header(batches, records));
            w.write('\n');
            String chain = "";
            long rows = 0;
            for (long i = 0; i < batches; i++) {
                Path p = part(i);
                if (!Files.exists(p)) {
                    throw mismatch("missing committed part " + p);
                }
                PartInfo info = inspect(p);
                if (!info.schemaMatches()) {
                    throw mismatch(p + " holds another Arrow schema than this mapping");
                }
                chain = FileBatchSink.chain(chain, info.typedSha256());
                rows += info.rows();
                w.write(partLine(i, info.fileSha256(), info.typedSha256(), info.rows(), i + 1 < batches));
                w.write('\n');
            }
            if (!chain.equals(chainSha256) || rows != records) {
                throw mismatch("the published parts (" + rows + " rows) do not match the committed batches (" + records + " rows)");
            }
            long n = countParts();
            if (n != batches) {
                throw mismatch(path + " holds " + n + " parts, " + batches + " were committed");
            }
            w.write(trailer(rows, chain));
            w.write('\n');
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
        } catch (RuntimeException e) {
            s.discard(null);
            throw e;
        }
        Checkpoint.point("after-complete");
    }

    private static final Pattern PART_LINE = Pattern.compile("\\{\"name\":\"(part-\\d{8}\\.arrow)\",\"sha256\":\"([0-9a-f]{64})\","
            + "\"typedSha256\":\"([0-9a-f]{64})\",\"rows\":(0|[1-9][0-9]{0,17})\\}(,?)");

    @Override
    public BatchSink.Committed completed(long batches, long records, String chainSha256) {
        if (form != Form.BATCHES) {
            return BatchSink.Committed.NO;
        }
        requireOpen();
        Path m = path.resolve(MANIFEST);
        if (!Files.exists(m)) {
            return BatchSink.Committed.NO;
        }
        try (InputStream in = Files.newInputStream(m); BufferedReader r = new BufferedReader(new InputStreamReader(in,
                StandardCharsets.UTF_8.newDecoder()), 4096)) {
            if (!header(batches, records).equals(line(r))) {
                throw mismatch(m + " belongs to another run or to different batches");
            }
            String chain = "";
            long rows = 0;
            for (long i = 0; i < batches; i++) {
                Matcher x = PART_LINE.matcher(line(r));
                if (!x.matches() || !x.group(1).equals(part(i).getFileName().toString()) || x.group(5).isEmpty() == (i + 1 < batches)) {
                    throw mismatch(m + " lists unexpected parts");
                }
                Path p = part(i);
                if (!Files.exists(p)) {
                    throw mismatch("missing listed part " + p);
                }
                PartInfo info = inspect(p);
                long listedRows = Long.parseLong(x.group(4));
                if (!info.fileSha256().equals(x.group(2)) || !info.typedSha256().equals(x.group(3)) || info.rows() != listedRows
                        || !info.schemaMatches()) {
                    throw mismatch(p + " differs from the manifest");
                }
                chain = FileBatchSink.chain(chain, info.typedSha256());
                rows += listedRows;
            }
            if (!chain.equals(chainSha256) || !trailer(rows, chain).equals(line(r)) || r.read() != -1) {
                throw mismatch(m + " does not describe the committed batches");
            }
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot read " + m + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
        if (countParts() != batches) {
            throw mismatch(path + " holds parts that the manifest does not list");
        }
        return BatchSink.Committed.YES;
    }

    private String header(long batches, long records) {
        return "{\"format\":\"" + MANIFEST_FORMAT + "\",\"version\":" + MANIFEST_VERSION + ",\"status\":\"COMPLETE\",\"run\":" + json(run.runId())
                + ",\"identity\":" + json(run.identity()) + ",\"mapping\":" + json(schema.identity()) + ",\"batches\":" + batches
                + ",\"records\":" + records + ",\"parts\":[";
    }

    private String partLine(long i, String fileSha, String typedSha, long rows, boolean more) {
        return "{\"name\":\"" + part(i).getFileName() + "\",\"sha256\":\"" + fileSha + "\",\"typedSha256\":\"" + typedSha + "\",\"rows\":"
                + rows + "}" + (more ? "," : "");
    }

    private static String trailer(long rows, String chain) {
        return "],\"rows\":" + rows + ",\"chain\":\"" + chain + "\"}";
    }

    /** JSON string literal (quotes, backslash and control characters escaped). */
    static String json(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                b.append('\\').append(c);
            } else if (c < 0x20) {
                b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /** One line of at most {@value #MAX_LINE} characters (without terminator); longer or missing lines are corrupt. */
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
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(path, "part-*.arrow")) {
            long n = 0;
            for (Path ignored : ds) {
                n++;
            }
            return n;
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot list " + path + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    static String fileSha256(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) {
                md.update(b, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchFileException e) {
            throw mismatch(p + " disappeared while it was verified");
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot read " + p + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }


    private static XmlException mismatch(String m) {
        return new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, m, XmlLocation.UNKNOWN);
    }

    private XmlException memory(String what, OutOfMemoryException e) {
        return new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "Arrow allocator limit " + options.allocatorLimit() + " bytes exceeded "
                + what + " (ArrowOptions.allocatorLimit): " + e.getMessage(), XmlLocation.UNKNOWN, options.allocatorLimit(), e);
    }

    private static XmlException io(String what, IOException e) {
        return new XmlException(XmlErrorCode.SINK_IO_ERROR, what + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
    }
}
