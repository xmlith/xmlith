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
package io.github.xmlith.pipeline.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.FileBatchSink;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.TransformPlan;

/**
 * Record sink of a BATCH run: groups output records into batches of {@code batchRecords} and streams
 * each serialized batch into the sink's private staging stream through a {@link Bounded} wrapper that counts, digests
 * and enforces the per-batch and the cumulative byte bound before a byte is written (no in-memory accumulation, no
 * copy). Batches the checkpoint records as committed are serialized again into a digest-only stream and verified: the
 * sink must confirm each one ({@code committed}: YES, or UNKNOWN for a sink that cannot tell; NO means the destination
 * lost committed output) and the replayed digest chain, record count and byte count must equal the checkpoint's at the
 * last committed batch. A committed batch is never skipped because of its ordinal alone. Later batches are reconciled
 * with the sink when the run resumes, committed in order, and recorded in the checkpoint after each commit.
 * <p>
 * Accounting: batches are segmented by transform output records ({@code candidates}, deterministic on
 * replay); each group reports the destination rows it carries ({@link BatchTarget.Group#rows()}: typed groups exclude
 * records rejected by the mapping, so a group may carry zero rows). The checkpoint records both: committedCandidates
 * (segmentation, bounded by {@code batchRecords}) and committedRecords (destination rows actually committed).
 */
public final class BatchRun implements RecordSink {
    private final BatchTarget sink;
    private final BatchOptions bo;
    private final Checkpoint cp;
    private final java.nio.file.Path ckDir;
    private final String runIdentity;
    private final boolean resumed;
    private final long maxOutputBytes;
    /** The committed state to verify by replay: the checkpoint's, or the destination's prefix. */
    private long cpLast;
    private long cpCandidates;
    private long cpRows;
    private final long cpBytes;
    private String cpChain;
    private boolean cpComplete;
    /** The destination's markers are the recovery authority (no per-batch checkpoint, no per-batch queries). */
    private boolean destination;
    private long out;
    public long lastCommitted = -1;
    /** Output records (segmentation candidates) of the committed batches. */
    public long committedCandidates;
    /** Destination rows of the committed batches. */
    public long committedRows;
    public long committedBytes;
    public String chain = "";
    public long committedThisRun;
    public long verified;
    public long reconciled;
    private BatchTarget.Group writer;
    private BatchSink.BatchId id;
    private boolean replay;
    private long inBatch;

    public BatchRun(BatchTarget sink, BatchOptions bo, Checkpoint cp, java.nio.file.Path ckDir, String runIdentity,
            boolean resumed, long maxOutputBytes, long cpLast, long cpCandidates, long cpRows, long cpBytes, String cpChain, boolean cpComplete) {
        this.sink = sink;
        this.bo = bo;
        this.cp = cp;
        this.ckDir = ckDir;
        this.runIdentity = runIdentity;
        this.resumed = resumed;
        this.maxOutputBytes = maxOutputBytes;
        this.cpLast = cpLast;
        this.cpCandidates = cpCandidates;
        this.cpRows = cpRows;
        this.cpBytes = cpBytes;
        this.cpChain = cpChain;
        this.cpComplete = cpComplete;
    }

    /**
     * Verify the replay against the destination's committed prefix (batches {@code 0..last}) instead of a
     * checkpoint; batches after it are committed without a per-batch reconciliation query (the prefix is authoritative and
     * a concurrent submitter is stopped by the marker's primary key), and no checkpoint is written per batch.
     */
    public void fromDestination(long last, long candidates, long rows, String chain, boolean complete) {
        this.destination = true;
        this.cpLast = last;
        this.cpCandidates = candidates;
        this.cpRows = rows;
        this.cpChain = chain;
        this.cpComplete = complete;
    }

    @Override
    public void open(OutputShape shape) {
    }

    @Override
    public void accept(RecordView record) {
        if (writer == null) {
            start(out / bo.batchRecords(), out);
        }
        out++;
        writer.accept(record);
        inBatch++;
        if (inBatch == bo.batchRecords()) {
            seal();
        }
    }

    private void start(long index, long first) {
        replay = index <= cpLast;
        if (!replay && cpComplete) {
            throw mismatch("the checkpoint records a completed run of " + (cpLast + 1) + " batches but the replay produces more: resume "
                    + "refused");
        }
        id = new BatchSink.BatchId(index, first, 0, key(index));
        long remaining = maxOutputBytes - committedBytes;
        long limit = Math.min(bo.maxBatchBytes(), remaining);
        if (limit <= 0) {
            throw limitError(maxOutputBytes, "the cumulative output bound maxOutputBytes is reached");
        }
        writer = sink.begin(id, replay, limit, limit == bo.maxBatchBytes() ? "batch " + index + " exceeds maxBatchBytes (" + limit
                + "); lower batchRecords" : "the cumulative output bound maxOutputBytes is reached");
    }

    @Override
    public void finish() {
        if (writer != null) {
            seal();
        }
    }

    @Override
    public void abort(XmlException cause) {
        discardOpen();
    }

    /** Drops a batch that is being staged (failure paths). */
    public void discardOpen() {
        if (writer != null && !replay && id != null) {
            sink.discard(id);
        }
        writer = null;
    }

    private void seal() {
        writer.finish();
        String sha = writer.sha256();
        long len = writer.length();
        long rows = writer.rows();
        id = new BatchSink.BatchId(id.index(), id.firstRecord(), inBatch, rows, id.key());
        long index = id.index();
        if (replay) {
            if (!destination) { // destination prefix: every replayed digest is bound by the prefix chain (verifyReplay)
                BatchSink.Committed c = sink.committed(id, sha);
                if (c == BatchSink.Committed.NO) {
                    throw mismatch("committed batch " + index + " is missing from the destination (" + sink.identity() + "): resume refused");
                }
            }
            verified++;
        } else {
            boolean publish = true;
            if (resumed && !destination) {
                BatchSink.Committed c = sink.committed(id, sha);
                if (c == BatchSink.Committed.YES) {
                    publish = false;
                    reconciled++;
                } else if (c == BatchSink.Committed.UNKNOWN && sink.guarantee() == BatchSink.Guarantee.AT_LEAST_ONCE && !bo.acceptDuplicates()) {
                    throw new XmlException(XmlErrorCode.CHECKPOINT_UNCERTAIN, "batch " + index + " may already be committed (the sink "
                            + "cannot tell); resuming could duplicate it (BatchOptions.acceptingDuplicates() to allow)", XmlLocation.UNKNOWN);
                }
            }
            if (publish) {
                Checkpoint.point("before-sink-commit");
                sink.commit(id, len, sha);
                committedThisRun++;
            } else {
                sink.discard(id);
            }
            Checkpoint.point("after-sink-commit");
        }
        chain = FileBatchSink.chain(chain, sha);
        lastCommitted = index;
        committedCandidates += inBatch;
        committedRows += rows;
        committedBytes += len;
        writer = null;
        inBatch = 0;
        if (replay) {
            if (index == cpLast) {
                verifyReplay();
            }
            return;
        }
        if (destination) {
            return; // the marker committed with the group is the durable record
        }
        cp.put("lastBatch", lastCommitted).put("committedCandidates", committedCandidates).put("committedRecords", committedRows)
                .put("committedBytes", committedBytes)
                .put("chain", chain).put("updated", java.time.Instant.now().toString());
        cp.write(ckDir);
        Checkpoint.point("after-checkpoint");
    }

    /** The replayed committed prefix must equal the checkpoint's (content chain, output records, rows, bytes). */
    private void verifyReplay() {
        if (!chain.equals(cpChain) || committedCandidates != cpCandidates || committedRows != cpRows
                || (!destination && committedBytes != cpBytes)) {
            throw mismatch("the replayed committed batches differ from the checkpoint (the committed output was produced from other "
                    + "content): resume refused");
        }
    }

    /** After the whole document: every batch the checkpoint records as committed must have been replayed and verified. */
    public void verifyReplayComplete() {
        if (lastCommitted < cpLast) {
            throw mismatch("the document produced " + (lastCommitted + 1) + " batches but the checkpoint records " + (cpLast + 1)
                    + " committed: resume refused");
        }
    }

    /** Batch idempotency key: canonical encoding of the run identity and the batch index. */
    private String key(long i) {
        return CanonicalId.of("batch-key").field("run").str(runIdentity).field("index").num(i).hex();
    }

    public long outputRecords() {
        return out;
    }

    static XmlException mismatch(String m) {
        return new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, m, XmlLocation.UNKNOWN);
    }

    static XmlException limitError(long limit, String m) {
        return new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, m, XmlLocation.UNKNOWN, limit, null);
    }

    /** Counting, digesting stream that rejects a write crossing its bound before forwarding any byte of it. */
    static final class Bounded extends OutputStream {
        final OutputStream out;
        final long limit;
        final String what;
        final MessageDigest md;
        long count;

        Bounded(OutputStream out, long limit, String what) {
            this.out = out;
            this.limit = limit;
            this.what = what;
            try {
                this.md = MessageDigest.getInstance("SHA-256");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void write(int b) throws IOException {
            check(1);
            out.write(b);
            md.update((byte) b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            check(len);
            out.write(b, off, len);
            md.update(b, off, len);
            count += len;
        }

        private void check(int len) {
            if (len > limit - count) {
                throw limitError(limit, what);
            }
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        void flushQuietly() {
            try {
                out.flush();
            } catch (IOException e) {
                throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot write the batch: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
            }
        }

        String hex() {
            return HexFormat.of().formatHex(md.digest());
        }
    }
}
