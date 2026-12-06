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

import java.util.List;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.transform.ParallelHooks;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.ValidationError;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationPolicy;
import io.github.xmlith.validate.internal.ErrorSink;
import io.github.xmlith.validate.internal.RecordValidator;

/**
 * Native record validation on parallel workers: each worker validates its records with its own
 * validator session in its own memory partition, against a per-record error sink; the outcomes are replayed into one
 * global sink in document order, so error lists, error limits, fail-fast and quarantine decisions and the counts equal
 * the sequential fused run's.
 */
public final class ParallelValidation implements ParallelHooks {
    private final RecordSchema schema;
    private final ValidationOptions options;
    private final int maxText;
    private final long workerBytes;
    private final ErrorSink global;
    public long seen;
    public long valid;
    public long quarantined;
    public long invalid;

    static final Object VALID = new Object();

    /** One record's result: its status, recorded errors and errors counted beyond the per-record recording bound. */
    record Outcome(int status, List<ValidationError> errors, long extra) {
        static final int OK = 0;
        static final int QUARANTINED = 1;
        static final int INVALID = 2;
        static final int STOPPED = 3;
        /** Aborted by a non-validation failure (that failure is the run's): counted as seen only. */
        static final int ABORTED = 4;
    }

    public ParallelValidation(RecordSchema schema, ValidationOptions options, int maxTextLength, long workerBytes) {
        this.schema = schema;
        this.options = options;
        this.maxText = maxTextLength;
        this.workerBytes = workerBytes;
        this.global = new ErrorSink(options);
    }

    public ErrorSink sink() {
        return global;
    }

    @Override
    public WorkerHook newWorker() {
        return new Worker(schema.workerSession(options, maxText, new MemoryBudget(workerBytes)));
    }

    @Override
    public XmlException merge(long ordinal, Object outcome) {
        seen++;
        if (outcome == VALID || outcome == null) {
            valid++;
            return null;
        }
        Outcome o = (Outcome) outcome;
        boolean cont = true;
        for (ValidationError e : o.errors()) {
            cont &= global.add(e.code(), e.recordOrdinal(), e.path(), e.location(), e.constraint(), e.diagnostic());
            if (!cont && options.policy() != ValidationPolicy.RECORD_QUARANTINE) {
                break; // the sequential validator stops at this error
            }
        }
        for (long k = 0; cont && k < o.extra(); k++) {
            cont &= global.add(null, ordinal + 1, "", XmlLocation.UNKNOWN, "", ""); // counted, not recorded (beyond maxErrors)
        }
        // an error that reaches the global limit stops the run exactly where the sequential run's validator stopped: the
        // record was seen but neither ended valid nor invalid (an aborted record's errors all precede its own failure)
        if (o.status() == Outcome.STOPPED || !cont && options.policy() != ValidationPolicy.RECORD_QUARANTINE) {
            return new XmlException(XmlErrorCode.RECORD_INVALID, "validation stopped the run (" + options.policy() + ")",
                    XmlLocation.UNKNOWN);
        }
        switch (o.status()) {
            case Outcome.OK -> valid++;
            case Outcome.QUARANTINED -> quarantined++;
            case Outcome.INVALID -> invalid++;
            default -> {
            }
        }
        return null;
    }

    /** A worker's hook: the sequential {@link ValidationHook} logic over the worker's session. */
    static final class Worker implements WorkerHook {
        final RecordSchema.Session session;
        final ValidationHook hook;
        final ErrorSink sink;
        long before;
        long beforeQ;
        long beforeI;
        boolean stopped;
        long highWater;

        Worker(RecordSchema.Session s) {
            this.session = s;
            this.hook = new ValidationHook(s, false);
            this.sink = s.sink();
        }

        @Override
        public void bind(XmlCursor fragment) {
            session.validator().rebind(fragment);
            before = hook.valid;
            beforeQ = hook.quarantined;
            beforeI = hook.invalid;
            stopped = false;
        }

        @Override
        public void beginRecord(String namespaceUri, String localName, long ordinal) {
            hook.beginRecord(namespaceUri, localName, ordinal);
        }

        @Override
        public void event(XmlEvent e) {
            hook.event(e);
        }

        @Override
        public boolean endRecord() {
            return hook.endRecord();
        }

        @Override
        public Object takeOutcome() {
            highWater = Math.max(highWater, session.memory().reserved());
            int status = stopped ? Outcome.STOPPED : hook.valid > before ? Outcome.OK : hook.quarantined > beforeQ ? Outcome.QUARANTINED
                    : hook.invalid > beforeI ? Outcome.INVALID : Outcome.ABORTED;
            if (status == Outcome.OK && sink.total() == 0) {
                return VALID;
            }
            Outcome o = new Outcome(status, List.copyOf(sink.errors()), sink.total() - sink.errors().size());
            sink.clear();
            session.validator().reset();
            return o;
        }

        @Override
        public XmlException stopped(RuntimeException e) {
            if (e instanceof RecordValidator.Stop) {
                stopped = true;
                return new XmlException(XmlErrorCode.RECORD_INVALID, "validation stopped the run", XmlLocation.UNKNOWN);
            }
            return null;
        }

        @Override
        public long memoryHighWater() {
            return highWater;
        }

        @Override
        public void close() {
            session.memory().release();
        }
    }
}
