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
package io.github.xmlith.parquet;

import dev.hardwood.HardwoodContext;
import dev.hardwood.Validity;
import dev.hardwood.schema.FileSchema;
import dev.hardwood.writer.ColumnBatch;
import dev.hardwood.writer.ColumnWriter;
import dev.hardwood.writer.ParquetFileWriter;
import dev.hardwood.writer.WriterConfig;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.FileBatchSink;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.RunLock;
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.BatchMemory;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;

/**
 * <b>EXPERIMENTAL</b> Apache Parquet destination of typed batches (SPI), written through the
 * Hadoop-free Hardwood writer ({@code dev.hardwood:hardwood-core:1.1.0.CR1}, a candidate release: the adapter, its file
 * layout and this API may change). Hadoop is never used. Two forms:
 * <ul>
 * <li>{@link #file(Path, ParquetOptions)} - {@code STAGED_DOCUMENT}: the whole document becomes one Parquet file. The
 * writer streams into an Xmlith-owned private staging file beside the target; the footer is finalized in
 * {@code prepare}; the file is published only in {@code commit} by Xmlith's no-clobber primitive (fsync, hard link,
 * directory fsync). Any failure - conversion, writer, limit, footer finalization, cancellation - publishes nothing
 * and removes the staging file.</li>
 * <li>{@link #batches(Path, ParquetOptions)} - {@code DURABLE_BATCHES} + {@code IDEMPOTENT}: one immutable, complete
 * Parquet file per group ({@code part-%08d.parquet}), staged and published the same way; the directory is owned through
 * the run lock; {@code complete} streams a bounded {@value #MANIFEST} (run, run identity, per part name, file SHA-256,
 * canonical typed SHA-256, rows; digest chain) and publishes it atomically. Reconciliation is <b>by content</b>:
 * {@link #committed} reads the part back with Hardwood and recomputes its canonical typed digest (YES / NO when absent /
 * {@code CHECKPOINT_MISMATCH}); an existing or incomplete part is never appended to, repaired or replaced.</li>
 * </ul>
 * Each chunk is handed to the column-oriented writer in one {@code writeBatch}; the mapping is documented in
 * {@code docs/integrations/parquet.md}. The writer encodes on a platform-thread pool of
 * {@link ParquetOptions#writerThreads()} threads (0 = the calling thread only; output bytes are identical); Hardwood
 * uses virtual threads only for read-ahead I/O, so writing is unaffected by the JDK 25.0.0–25.0.2 virtual-thread park
 * defect JDK-8369227. One sink serves one run; it is driven on one thread.
 */
public final class ParquetTypedSink implements TypedBatchSink {
    /** File extension of BATCH parts. */
    public static final String EXTENSION = "parquet";
    /** The BATCH manifest (published last; consumers trust only a directory holding it). */
    public static final String MANIFEST = "_MANIFEST.json";
    static final int MANIFEST_VERSION = 1;
    private static final int MAX_LINE = 1024;
    private static final byte[] EMPTY = new byte[0];
    /** Estimated JVM cost of one per-cell {@code byte[]} beyond its payload (header + reference), for scratch accounting. */
    private static final long CELL_OVERHEAD = 24;
    private static final Pattern PART_LINE = Pattern.compile(
            "\\{\"name\":\"(part-\\d{8}\\.parquet)\",\"sha256\":\"([0-9a-f]{64})\",\"typedSha256\":\"([0-9a-f]{64})\",\"rows\":(0|[1-9]\\d{0,18})\\},?");

    private final Path file;
    private final Path dir;
    private final ParquetOptions options;
    private final WriterConfig config;

    private BatchSchema schema;
    private FileSchema fileSchema;
    private Map<String, String> metadata;
    private List<String> expectedColumns;
    private HardwoodContext context;
    private BatchMemory scratch;
    /** The run's shared budget (attached by the engine), or null when driven directly. */
    private BatchMemory shared;
    private long scratchHeld;
    private BatchSink.Run run;
    private RunLock lock;
    private long staleCleaned;
    private boolean closed;

    // the group being staged
    private Stage stage;
    private StagedOutputFile out;
    private ParquetFileWriter writer;
    private ColumnWriter columns;
    private long stagedIndex = -1;
    private long groupRows;
    private boolean prepared;
    private boolean failed;

    /**
     * Test hook (evidence only): when set, {@code prepare} records the writer's own peak of retained row-group bytes
     * (Hardwood's package-private {@code peakRetainedBytes()}, read reflectively; -1 when unavailable). Off by default.
     */
    static volatile boolean testObserveWriter;
    private long writerPeak = -1;

    private ParquetTypedSink(Path file, Path dir, ParquetOptions options) {
        this.file = file;
        this.dir = dir;
        this.options = Objects.requireNonNull(options, "options");
        this.config = ParquetMapping.config(options);
    }

    /** STAGED_DOCUMENT: the document as one Parquet file published no-clobber at {@code target} after it is complete and valid. */
    public static ParquetTypedSink file(Path target, ParquetOptions options) {
        return new ParquetTypedSink(Objects.requireNonNull(target, "target").toAbsolutePath().normalize(), null, options);
    }

    /** DURABLE_BATCHES + IDEMPOTENT: one immutable Parquet part per batch in {@code directory}, then a verified manifest. */
    public static ParquetTypedSink batches(Path directory, ParquetOptions options) {
        return new ParquetTypedSink(null, Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize(), options);
    }

    public ParquetOptions options() {
        return options;
    }

    /** BATCH part {@code index} ({@code part-%08d.parquet}). */
    public Path part(long index) {
        if (dir == null) {
            throw new IllegalStateException("not a BATCH sink");
        }
        return dir.resolve(String.format("part-%08d.%s", index, EXTENSION));
    }

    /** Stale staging files of crashed runs removed by {@link #open} (BATCH). */
    public long staleCleaned() {
        return staleCleaned;
    }

    /** Writer peak of retained row-group bytes observed by the test hook, or -1. */
    long writerPeakRetainedBytes() {
        return writerPeak;
    }

    private static long observePeak(ParquetFileWriter w) {
        try {
            java.lang.reflect.Method m = ParquetFileWriter.class.getDeclaredMethod("peakRetainedBytes");
            m.setAccessible(true);
            return (long) m.invoke(w);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    /** Peak of the Xmlith-owned conversion scratch ({@link ParquetOptions#maxScratchBytes()}) over the run. */
    public long scratchHighWater() {
        return scratch == null ? 0 : scratch.highWater();
    }

    /** Mirrors every scratch reservation into the run's {@code BatchMemory}. */
    @Override
    public void attach(BatchMemory memory) {
        this.shared = memory;
    }

    @Override
    public Set<Capability> capabilities() {
        return dir != null ? EnumSet.of(Capability.DURABLE_BATCHES, Capability.IDEMPOTENT) : EnumSet.of(Capability.STAGED_DOCUMENT);
    }

    /** Destination identity, bound into checkpoints: the path and the writer layout (codec, page/row-group targets, writer build). */
    @Override
    public String identity() {
        return dir != null ? "parquet-batches:v1:" + dir + ":" + options.identity() : "parquet-file:v1:" + file + ":" + options.identity();
    }


    @Override
    public void open(BatchSchema schema, BatchSink.Run run) {
        if (this.schema != null || closed) {
            throw new IllegalStateException("a ParquetTypedSink serves one run");
        }
        this.schema = Objects.requireNonNull(schema, "schema");
        this.run = Objects.requireNonNull(run, "run");
        try {
            fileSchema = ParquetMapping.fileSchema(schema);
        } catch (RuntimeException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "the typed schema cannot be expressed as a Parquet schema: " + e.getMessage(),
                    XmlLocation.UNKNOWN, -1, e);
        }
        metadata = ParquetMapping.metadata(schema, options);
        expectedColumns = ParquetMapping.describe(fileSchema);
        scratch = new BatchMemory(options.maxScratchBytes());
        if (dir != null) {
            openDirectory();
        } else if (Files.exists(file)) {
            throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, file + " already exists (not replaced)", XmlLocation.UNKNOWN);
        }
        // platform-thread encoding pool (0 = calling thread); Hardwood starts virtual threads only for read-ahead I/O,
        // which a writer does not use, so the pool is unaffected by JDK-8369227
        context = HardwoodContext.create(options.writerThreads());
    }

    private void openDirectory() {
        lock = RunLock.acquire(dir, "Parquet batch output directory");
        try {
            if (Files.exists(dir.resolve(MANIFEST)) && !run.resumed()) {
                throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, dir + " already holds a complete batch output (" + MANIFEST + ")",
                        XmlLocation.UNKNOWN);
            }
            if (!run.resumed()) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "part-*." + EXTENSION)) {
                    if (ds.iterator().hasNext()) {
                        throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, dir + " holds parts of another run without a checkpoint",
                                XmlLocation.UNKNOWN);
                    }
                }
            }
            for (String glob : new String[] {".part-*.staging", "." + MANIFEST + ".*.staging"}) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, glob)) {
                    for (Path p : ds) {
                        Files.deleteIfExists(p); // we own the directory: no other run is staging here
                        staleCleaned++;
                    }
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
    public void beginBatch(BatchSink.BatchId id) {
        requireOpen();
        if (stage != null) {
            throw new IllegalStateException("group " + stagedIndex + " is still staged");
        }
        Path target = dir != null ? part(id.index()) : file;
        Stage s = Stage.stagedFile(target, false, null, null);
        try {
            StagedOutputFile o = new StagedOutputFile(target.toString(), s.stream(), options.maxPartBytes());
            ParquetFileWriter w = ParquetFileWriter.create(o, fileSchema, config, context);
            w.keyValueMetadata(metadata);
            stage = s;
            out = o;
            writer = w;
            columns = w.columnWriter();
        } catch (IOException | RuntimeException e) {
            stage = null;
            out = null;
            writer = null;
            discardQuietly(s);
            throw failure(XmlErrorCode.SINK_IO_ERROR, "cannot start the Parquet file " + target, e);
        }
        stagedIndex = id.index();
        groupRows = 0;
        prepared = false;
        failed = false;
    }

    @Override
    public void accept(TypedBatch chunk) {
        requireGroup();
        int n = chunk.rows();
        if (n == 0) {
            return;
        }
        if (groupRows + n > options.maxPartRows()) {
            failed = true;
            throw new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, "the Parquet file would exceed maxPartRows (" + options.maxPartRows()
                    + " rows)", XmlLocation.UNKNOWN, options.maxPartRows(), null);
        }
        try {
            columns.writeBatch(b -> fill(b, chunk, n));
            groupRows += n;
        } catch (IOException | RuntimeException e) {
            failed = true;
            throw failure(XmlErrorCode.SINK_IO_ERROR, "the Parquet writer failed on a chunk of " + n + " rows", e);
        } finally {
            releaseScratch();
        }
    }

    /** Finalizes the file in staging (last row group, page index, footer, trailing magic); publishes nothing. */
    @Override
    public void prepare(BatchSink.BatchId id) {
        requireGroup();
        if (prepared) {
            return;
        }
        if (failed) {
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, "the Parquet file failed and cannot be finalized", XmlLocation.UNKNOWN);
        }
        if (testObserveWriter) {
            writerPeak = Math.max(writerPeak, observePeak(writer));
        }
        try {
            writer.close(); // writes into staging only: StagedOutputFile.close() flushes, publication is commit's
        } catch (IOException | RuntimeException e) {
            failed = true;
            XmlException x = failure(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot finalize the Parquet footer", e);
            discard(id); // nothing is published; the staging file is removed now
            throw x;
        }
        prepared = true;
    }

    /** Publishes the finalized file (no-clobber). BATCH: an existing part is accepted only with identical typed content. */
    @Override
    public void commit(BatchSink.BatchId id, long logicalBytes, String sha256) {
        requireGroup();
        if (dir != null && stagedIndex != id.index()) {
            throw new IllegalStateException("batch " + id.index() + " was not staged");
        }
        prepare(id);
        Stage s = stage;
        Path target = dir != null ? part(id.index()) : file;
        clearGroup();
        if (dir != null && Files.exists(target)) {
            discardQuietly(s);
            if (committed(id, Objects.requireNonNull(sha256, "BATCH groups carry a digest")) == BatchSink.Committed.YES) {
                return; // idempotent re-commit of identical content
            }
            throw mismatch(target + " exists with different content");
        }
        try {
            if (dir != null) {
                Checkpoint.point("part-staged");
            }
            s.commit();
        } catch (RuntimeException e) {
            if (e instanceof XmlException x) {
                s.discard(x);
            } else {
                discardQuietly(s);
            }
            throw e;
        }
        if (dir != null) {
            Checkpoint.point("part-published");
        }
    }

    @Override
    public void discard(BatchSink.BatchId id) {
        ParquetFileWriter w = writer;
        Stage s = stage;
        clearGroup();
        if (w != null) {
            try {
                w.abort(); // a no-op once closed; never publishes (StagedOutputFile does not publish)
            } catch (IOException | RuntimeException ignored) {
                // the staging file is removed below
            }
        }
        if (s != null) {
            discardQuietly(s);
        }
        releaseScratch();
    }

    @Override
    public void abort(XmlException cause) {
        discard(null); // committed parts stay
    }

    @Override
    public void close() {
        discard(null);
        closed = true;
        if (context != null) {
            try {
                context.close();
            } catch (RuntimeException ignored) {
                // no pool: nothing to wait for
            }
            context = null;
        }
        if (lock != null) {
            lock.close();
            lock = null;
        }
    }

    private void clearGroup() {
        stage = null;
        out = null;
        writer = null;
        columns = null;
        stagedIndex = -1;
        prepared = false;
    }

    private static void discardQuietly(Stage s) {
        try {
            s.discard(null);
        } catch (RuntimeException ignored) {
            // a private, hidden staging name; removed by the next open (BATCH)
        }
    }

    private void requireOpen() {
        if (schema == null || closed) {
            throw new IllegalStateException("the sink is not open");
        }
    }

    private void requireGroup() {
        requireOpen();
        if (writer == null) {
            throw new IllegalStateException("no group is staged");
        }
    }


    private void fill(ColumnBatch b, TypedBatch chunk, int n) {
        for (int c = 0; c < schema.size(); c++) {
            BatchColumn col = schema.column(c);
            Validity v = col.nullable() ? Validity.of(chunk.validity(c)) : null;
            switch (col.kind()) {
                case INT32, DATE, OFFSET_SECONDS -> {
                    int[] a = exact(chunk.ints(c), n);
                    if (v == null) {
                        b.ints(c, a);
                    } else {
                        b.ints(c, a, v);
                    }
                }
                case INT64, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> {
                    long[] a = exact(chunk.longs(c), n);
                    if (v == null) {
                        b.longs(c, a);
                    } else {
                        b.longs(c, a, v);
                    }
                }
                case FLOAT64 -> {
                    double[] a = exact(chunk.doubles(c), n);
                    if (v == null) {
                        b.doubles(c, a);
                    } else {
                        b.doubles(c, a, v);
                    }
                }
                case BOOLEAN -> {
                    reserve(n, "BOOLEAN conversion");
                    byte[] src = chunk.bytes(c);
                    boolean[] a = new boolean[n];
                    for (int r = 0; r < n; r++) {
                        a[r] = src[r] != 0;
                    }
                    if (v == null) {
                        b.booleans(c, a);
                    } else {
                        b.booleans(c, a, v);
                    }
                }
                case PRESENCE -> {
                    reserve(4L * n, "PRESENCE conversion");
                    byte[] src = chunk.bytes(c);
                    int[] a = new int[n];
                    for (int r = 0; r < n; r++) {
                        a[r] = src[r];
                    }
                    if (v == null) {
                        b.ints(c, a);
                    } else {
                        b.ints(c, a, v);
                    }
                }
                case DECIMAL -> {
                    if (ParquetMapping.int64Decimal(col)) {
                        long[] a = decimalLongs(chunk, c, col, n, v);
                        if (v == null) {
                            b.longs(c, a);
                        } else {
                            b.longs(c, a, v);
                        }
                    } else {
                        byte[][] a = decimalCells(chunk, c, col, n, v);
                        if (v == null) {
                            b.fixed(c, a);
                        } else {
                            b.fixed(c, a, v);
                        }
                    }
                }
                case STRING -> {
                    byte[][] a = strings(chunk, c, n, v);
                    if (v == null) {
                        b.bytes(c, a);
                    } else {
                        b.bytes(c, a, v);
                    }
                }
            }
        }
    }

    /** The borrowed array itself when it holds exactly the chunk's rows (a full chunk), else an accounted exact-length copy. */
    private int[] exact(int[] a, int n) {
        if (a.length == n) {
            return a;
        }
        reserve(4L * n, "partial-chunk copy");
        return Arrays.copyOf(a, n);
    }

    private long[] exact(long[] a, int n) {
        if (a.length == n) {
            return a;
        }
        reserve(8L * n, "partial-chunk copy");
        return Arrays.copyOf(a, n);
    }

    private double[] exact(double[] a, int n) {
        if (a.length == n) {
            return a;
        }
        reserve(8L * n, "partial-chunk copy");
        return Arrays.copyOf(a, n);
    }

    /** DECIMAL p <= 18: the 16-byte big-endian unscaled value narrowed to a long (exact: verified sign extension). */
    private long[] decimalLongs(TypedBatch chunk, int c, BatchColumn col, int n, Validity v) {
        reserve(8L * n, "INT64 decimal conversion");
        byte[] src = chunk.bytes(c);
        int w = col.decimalWidth();
        long[] a = new long[n];
        for (int r = 0; r < n; r++) {
            if (v != null && v.isNull(r)) {
                continue;
            }
            int base = r * w;
            long x = 0;
            for (int i = base + w - 8; i < base + w; i++) {
                x = (x << 8) | (src[i] & 0xff);
            }
            byte sign = (byte) (x < 0 ? -1 : 0);
            for (int i = base; i < base + w - 8; i++) {
                if (src[i] != sign) {
                    throw new IllegalStateException("decimal value of column '" + col.name() + "' exceeds 64 bits at precision "
                            + col.precision());
                }
            }
            a[r] = x;
        }
        return a;
    }

    /** DECIMAL p > 18: per-cell copies of the fixed-width values (the writer's binary API takes one array per value). */
    private byte[][] decimalCells(TypedBatch chunk, int c, BatchColumn col, int n, Validity v) {
        int w = col.decimalWidth();
        reserve(16 + 8L * n + (long) n * (w + CELL_OVERHEAD), "FIXED_LEN_BYTE_ARRAY decimal cells");
        byte[] src = chunk.bytes(c);
        byte[][] a = new byte[n][];
        for (int r = 0; r < n; r++) {
            if (v == null || !v.isNull(r)) {
                a[r] = Arrays.copyOfRange(src, r * w, r * w + w);
            }
        }
        return a;
    }

    /** STRING: per-cell copies of the UTF-8 values (the writer's binary API takes one array per value); empty strings share one array. */
    private byte[][] strings(TypedBatch chunk, int c, int n, Validity v) {
        int[] off = chunk.offsets(c);
        reserve(16 + 8L * n + (off[n] - off[0]) + (long) n * CELL_OVERHEAD, "STRING cells");
        byte[] utf8 = chunk.utf8Buffer(c);
        byte[][] a = new byte[n][];
        for (int r = 0; r < n; r++) {
            if (v == null || !v.isNull(r)) {
                int s = off[r];
                int e = off[r + 1];
                a[r] = s == e ? EMPTY : Arrays.copyOfRange(utf8, s, e);
            }
        }
        return a;
    }

    private void reserve(long bytes, String what) {
        long free = scratch.limit() - scratch.used();
        if (bytes > free) {
            throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "Parquet conversion scratch limit maxScratchBytes=" + scratch.limit()
                    + " exceeded by " + what + " (" + bytes + " bytes requested, " + scratch.used() + " in use)", XmlLocation.UNKNOWN,
                    scratch.limit(), null);
        }
        if (shared != null) {
            shared.reserve(bytes, "Parquet conversion scratch: " + what); // the run's budget (WORKING_MEMORY_LIMIT)
        }
        scratch.reserve(bytes, what);
        scratchHeld += bytes;
    }

    private void releaseScratch() {
        if (scratchHeld > 0) {
            scratch.release(scratchHeld);
            if (shared != null) {
                shared.release(scratchHeld);
            }
            scratchHeld = 0;
        }
    }

    /** Maps a writer failure: a part-limit stop is OUTPUT_SIZE_LIMIT, an Xmlith failure stays itself, the rest is {@code code}. */
    private XmlException failure(XmlErrorCode code, String what, Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof StagedOutputFile.LimitReached) {
                return new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, t.getMessage(), XmlLocation.UNKNOWN, options.maxPartBytes(), e);
            }
            if (t instanceof XmlException x) {
                return x;
            }
        }
        return new XmlException(code, what + ": " + e, XmlLocation.UNKNOWN, -1, e);
    }


    /** Reads an existing part with Hardwood and recomputes its canonical typed digest: YES, NO (absent) or CHECKPOINT_MISMATCH. */
    @Override
    public BatchSink.Committed committed(BatchSink.BatchId id, String sha256) {
        if (dir == null) {
            return BatchSink.Committed.UNKNOWN;
        }
        requireOpen();
        Path p = part(id.index());
        if (!Files.exists(p)) {
            return BatchSink.Committed.NO;
        }
        ParquetReadback.Result r = verifiedRead(p);
        if (r.typedSha256().equals(sha256)) {
            if (r.rows() != id.rows()) {
                throw mismatch(p + " holds " + r.rows() + " rows but the batch has " + id.rows());
            }
            return BatchSink.Committed.YES;
        }
        throw mismatch(p + " exists with content that differs from the replayed batch");
    }

    /** Reads a part and checks that it is a complete file of exactly this mapping and layout; any defect is CHECKPOINT_MISMATCH. */
    private ParquetReadback.Result verifiedRead(Path p) {
        ParquetReadback.Result r;
        try {
            r = ParquetReadback.read(p, context, null);
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, p + " is not a readable Parquet part: " + e.getMessage(), XmlLocation.UNKNOWN,
                    -1, e);
        }
        if (!expectedColumns.equals(r.columns())) {
            throw mismatch(p + " has another Parquet schema than this mapping");
        }
        if (!schema.identity().equals(r.metadata().get(ParquetMapping.KEY_SCHEMA))
                || !options.identity().equals(r.metadata().get(ParquetMapping.KEY_LAYOUT))) {
            throw mismatch(p + " was written with another mapping or writer layout");
        }
        if (r.footerRows() != r.rows() || r.rows() > 0 && !r.codecs().equals(List.of(options.codec().name()))) {
            throw mismatch(p + " does not match the configured codec or its footer row count");
        }
        return r;
    }

    @Override
    public void complete(long batches, long records, String chainSha256) {
        requireOpen();
        if (dir == null) {
            return;
        }
        Checkpoint.point("before-complete");
        Stage s = Stage.stagedFile(dir.resolve(MANIFEST), false, null, null);
        try {
            // one pass, constant memory: every part is read back by content and listed; published only if the chain verifies
            Writer w = new OutputStreamWriter(s.stream(), StandardCharsets.UTF_8);
            w.write(header(batches, records));
            String c = "";
            long rows = 0;
            for (long i = 0; i < batches; i++) {
                Path p = part(i);
                if (!Files.exists(p)) {
                    throw mismatch("missing committed part " + p);
                }
                ParquetReadback.Result r = verifiedRead(p);
                c = FileBatchSink.chain(c, r.typedSha256());
                rows += r.rows();
                w.write(partLine(i, fileDigest(p), r.typedSha256(), r.rows(), i + 1 < batches));
            }
            if (!c.equals(chainSha256) || rows != records) {
                throw mismatch("the published parts do not match the committed batches");
            }
            long n = countParts();
            if (n != batches) {
                throw mismatch(dir + " holds " + n + " parts, " + batches + " were committed");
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
        } catch (RuntimeException e) {
            discardQuietly(s);
            throw e;
        }
        Checkpoint.point("after-complete");
    }

    private String header(long batches, long records) {
        return "{\"format\":\"xmlith-parquet-batches\",\"version\":" + MANIFEST_VERSION + ",\"status\":\"COMPLETE\",\"run\":\"" + run.runId()
                + "\",\"identity\":\"" + run.identity() + "\",\"schema\":\"" + schema.identity() + "\",\"codec\":\"" + options.codec()
                + "\",\"batches\":" + batches + ",\"records\":" + records + ",\"parts\":[\n";
    }

    private String partLine(long i, String fileSha, String typedSha, long rows, boolean more) {
        return "{\"name\":\"" + part(i).getFileName() + "\",\"sha256\":\"" + fileSha + "\",\"typedSha256\":\"" + typedSha + "\",\"rows\":" + rows
                + "}" + (more ? "," : "") + "\n";
    }

    @Override
    public BatchSink.Committed completed(long batches, long records, String chainSha256) {
        requireOpen();
        if (dir == null) {
            return BatchSink.Committed.NO;
        }
        Path m = dir.resolve(MANIFEST);
        if (!Files.exists(m)) {
            return BatchSink.Committed.NO;
        }
        try (InputStream in = Files.newInputStream(m); BufferedReader r = new BufferedReader(new InputStreamReader(in,
                StandardCharsets.UTF_8.newDecoder()), 4096)) {
            if (!header(batches, records).equals(line(r) + "\n")) {
                throw mismatch(m + " belongs to another run or to different batches");
            }
            String c = "";
            for (long i = 0; i < batches; i++) {
                String l = line(r);
                Matcher x = PART_LINE.matcher(l);
                if (!x.matches()) {
                    throw mismatch(m + " lists unexpected parts");
                }
                long rows = Long.parseLong(x.group(4));
                if (!(l + "\n").equals(partLine(i, x.group(2), x.group(3), rows, i + 1 < batches))) {
                    throw mismatch(m + " lists unexpected parts");
                }
                Path p = part(i);
                if (!Files.exists(p) || !fileDigest(p).equals(x.group(2))) {
                    throw mismatch(p + " is missing or differs from the manifest");
                }
                c = FileBatchSink.chain(c, x.group(3));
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
        return BatchSink.Committed.YES;
    }

    /** One line of at most {@value #MAX_LINE} characters (without its terminator); longer or missing lines are corrupt. */
    private static String line(Reader r) throws IOException {
        StringBuilder b = new StringBuilder(256);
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
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "part-*." + EXTENSION)) {
            long n = 0;
            for (Path ignored : ds) {
                n++;
            }
            return n;
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    static String fileDigest(Path p) {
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
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static XmlException mismatch(String m) {
        return new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, m, XmlLocation.UNKNOWN);
    }
}
