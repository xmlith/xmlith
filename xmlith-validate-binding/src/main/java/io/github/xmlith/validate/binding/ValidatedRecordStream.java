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
package io.github.xmlith.validate.binding;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlName;
import io.github.xmlith.binding.XmlCodec;
import io.github.xmlith.binding.spi.BindingReader;
import io.github.xmlith.validate.ValidationCode;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationPolicy;
import io.github.xmlith.validate.ValidationReport;
import io.github.xmlith.validate.internal.ErrorSink;
import io.github.xmlith.validate.internal.RecordValidator;

/**
 * Validated, bound records in document order. A record is returned only after its END_ELEMENT was
 * validated and its object fully constructed. Records are <b>provisional</b> until {@link #isComplete()}: malformed
 * trailing input still fails the document. Single-threaded; close it (or exhaust it) to release the cursor.
 */
public final class ValidatedRecordStream<T> implements Iterator<T>, AutoCloseable {
    private final ValidatingBinder.Run run;
    private final XmlCodec<T> codec;
    private final List<XmlName> ancestors;
    private final ValidationOptions options;
    private final XmlCursor c;
    private final BindingReader in;
    private final RecordValidator v;
    private final ErrorSink sink;
    private final String rootUri;
    private final String rootLocal;
    private int depth;
    private int matched;
    private T next;
    private boolean done;
    private boolean complete;
    private long seen;
    private long delivered;
    private long quarantined;
    private XmlException failure;

    ValidatedRecordStream(ValidatingBinder.Run run, XmlCodec<T> codec, List<XmlName> ancestors, ValidationOptions options) {
        this.run = run;
        this.codec = codec;
        this.ancestors = ancestors;
        this.options = options;
        this.c = run.cursor();
        this.in = run.in();
        this.v = run.tap().v;
        this.sink = run.session().sink();
        this.rootUri = codec.elementName().namespaceUri();
        this.rootLocal = codec.elementName().localName();
    }

    private boolean step(int i) {
        XmlName a = ancestors.get(i);
        return a.localName().isEmpty() || in.isElement(a.namespaceUri(), a.localName());
    }

    private static boolean terminal(XmlException x) {
        XmlErrorCategory k = x.category();
        return !(k == XmlErrorCategory.BINDING_ERROR || k == XmlErrorCategory.CONVERSION_ERROR || k == XmlErrorCategory.RECORD_VALIDATION);
    }

    private void advance() {
        try {
            for (;;) {
                XmlEvent e = c.next();
                if (e == XmlEvent.START_ELEMENT) {
                    depth++;
                    if (matched == depth - 1 && depth - 1 == ancestors.size() && in.isElement(rootUri, rootLocal)) {
                        if (record()) {
                            return;
                        }
                        continue;
                    }
                    if (matched == depth - 1 && depth <= ancestors.size() && step(depth - 1)) {
                        matched = depth;
                    } else {
                        c.skipSubtree();
                        depth--;
                    }
                } else if (e == XmlEvent.END_ELEMENT) {
                    if (matched == depth) {
                        matched--;
                    }
                    depth--;
                } else if (e == XmlEvent.END_DOCUMENT) {
                    done = true;
                    complete = true;
                    in.close();
                    return;
                }
            }
        } catch (RecordValidator.Stop stop) {
            fail(null);
            throw new io.github.xmlith.validate.ValidationException(report());
        } catch (RuntimeException | Error x) {
            fail(x instanceof XmlException xe ? xe : null);
            throw x;
        }
    }

    /** Validates and binds one record at the current START_ELEMENT; true if a record is ready. */
    private boolean record() {
        seen++;
        int recordDepth = depth;
        v.beginRecord(rootUri, rootLocal, seen);
        run.tap().active = true;
        try {
            v.start(); // the record's start tag came from the framing loop, not through the reader
            in.beginRecord();
            T value = codec.read(in);
            in.endRecord();
            run.tap().active = false;
            depth--;
            if (v.recordErrors() > 0) {
                throw new RecordValidator.Stop(); // defensive: a recorded error never publishes the object
            }
            next = value;
            delivered++;
            return true;
        } catch (XmlException x) {
            run.tap().active = false;
            in.endRecord();
            if (options.policy() != ValidationPolicy.RECORD_QUARANTINE || terminal(x)) {
                if (x instanceof RecordValidator.Rejected) {
                    throw new RecordValidator.Stop();
                }
                throw x;
            }
            if (!(x instanceof RecordValidator.Rejected)) {
                sink.add(ValidationCode.RECORD_BINDING, seen, "", x.location(), x.code().name(), "record could not be bound");
            }
            quarantined++;
            if (c.event() != XmlEvent.END_ELEMENT || c.depth() != recordDepth) {
                for (;;) {
                    XmlEvent e = c.next();
                    if (e == XmlEvent.END_ELEMENT && c.depth() == recordDepth) {
                        break;
                    }
                }
            }
            v.reset();
            depth--;
            if (quarantined > options.maxQuarantinedRecords()) {
                throw new RecordValidator.Stop();
            }
            return false;
        }
    }

    private void fail(XmlException x) {
        done = true;
        failure = x;
        next = null;
        in.close();
    }

    @Override
    public boolean hasNext() {
        if (next == null && !done) {
            advance();
        }
        return next != null;
    }

    @Override
    public T next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        T x = next;
        next = null;
        return x;
    }

    /** True only after END_DOCUMENT was reached: every delivered record is then final. */
    public boolean isComplete() {
        return complete;
    }

    /** Records delivered so far are provisional while this is true. */
    public boolean provisional() {
        return !complete;
    }

    public long quarantined() {
        return quarantined;
    }

    /** Current report; final once the stream is complete or failed. */
    public ValidationReport report() {
        ValidationReport.Status st;
        if (failure != null) {
            st = ValidationReport.Status.FAILED;
        } else if (!complete) {
            st = ValidationReport.Status.INVALID;
        } else {
            st = quarantined > 0 ? ValidationReport.Status.VALID_WITH_REJECTS : ValidationReport.Status.VALID;
        }
        if (!complete && failure == null && sink.errors().isEmpty() && !done) {
            st = ValidationReport.Status.INVALID; // incomplete: never VALID before the document ended
        }
        return new ValidationReport(st, ValidationReport.DocumentValidation.NOT_ASSESSED, complete, seen, delivered, quarantined,
                sink.errors(), sink.limitReached() || quarantined > options.maxQuarantinedRecords(), "native:NP-1+binding", failure,
                c instanceof io.github.xmlith.core.internal.CursorImpl ci ? ci.managedHighWater() : -1);
    }

    @Override
    public void close() {
        done = true;
        next = null;
        in.close();
    }
}
