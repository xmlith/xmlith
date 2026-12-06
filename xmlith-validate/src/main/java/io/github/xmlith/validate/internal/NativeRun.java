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
package io.github.xmlith.validate.internal;

import java.util.List;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationPolicy;
import io.github.xmlith.validate.ValidationReport;

/** Validation-only driver for the native profile: one pass over the cursor, complete well-formedness checking. */
public final class NativeRun {
    private NativeRun() {
    }

    public static ValidationReport run(CompiledSchema schema, XmlEngine engine, XmlSource source, RecordSelection sel, ValidationOptions o) {
        if (sel.isDocument() && o.policy() == ValidationPolicy.RECORD_QUARANTINE) {
            throw new IllegalArgumentException("RECORD_QUARANTINE requires a record selection");
        }
        Model.ElementDecl recordDecl = null;
        if (!sel.isDocument()) {
            recordDecl = schema.root(sel.record().namespaceUri(), sel.record().localName());
            if (recordDecl == null) {
                throw new IllegalArgumentException("record element " + sel.record() + " is not a global element of the schema");
            }
        }
        ErrorSink sink = new ErrorSink(o);
        long seen = 0;
        long valid = 0;
        long quarantined = 0;
        boolean completed = false;
        boolean quarantineLimit = false;
        XmlException failure = null;
        XmlCursor c = null;
        long hw = -1;
        try {
            c = engine.open(source);
            RecordValidator v = new RecordValidator(schema, sink, Reservation.attach(c, true), c, engine.limits().maxTextLength());
            List<XmlName> anc = sel.ancestors();
            int depth = 0;
            int matched = 0;
            for (;;) {
                XmlEvent e = c.next();
                if (e == XmlEvent.END_DOCUMENT) {
                    completed = true;
                    break;
                }
                if (e != XmlEvent.START_ELEMENT) {
                    if (e == XmlEvent.END_ELEMENT) {
                        if (matched == depth) {
                            matched--;
                        }
                        depth--;
                    }
                    continue;
                }
                depth++;
                boolean isRecord;
                if (sel.isDocument()) {
                    isRecord = depth == 1;
                } else {
                    isRecord = matched == depth - 1 && depth - 1 == anc.size() && c.localName().equals(sel.record().localName())
                            && c.namespaceUri().equals(sel.record().namespaceUri());
                }
                if (isRecord) {
                    seen++;
                    if (sel.isDocument()) {
                        v.beginDocument();
                    } else {
                        v.beginRecord(recordDecl, seen);
                    }
                    try {
                        subtree(c, v);
                        if (v.recordErrors() == 0) {
                            valid++;
                        }
                    } catch (RecordValidator.Rejected r) {
                        quarantined++;
                        skipRest(c, depth);
                        v.reset();
                        if (quarantined > o.maxQuarantinedRecords()) {
                            quarantineLimit = true;
                            break;
                        }
                    }
                    depth--;
                    continue;
                }
                if (!sel.isDocument() && matched == depth - 1 && depth <= anc.size() && step(c, anc.get(depth - 1))) {
                    matched = depth;
                } else {
                    c.skipSubtree();
                    depth--;
                }
            }
        } catch (RecordValidator.Stop stop) {
            // FAIL_FAST or error limit: INVALID, document not read further
        } catch (XmlException x) {
            failure = x;
        } finally {
            if (c != null) {
                c.close();
                if (c instanceof io.github.xmlith.core.internal.CursorImpl ci) {
                    hw = ci.managedHighWater();
                }
            }
        }
        boolean limit = sink.limitReached() && o.policy() != ValidationPolicy.RECORD_QUARANTINE || quarantineLimit;
        ValidationReport.Status st;
        if (failure != null) {
            st = ValidationReport.Status.FAILED;
        } else if (limit || (o.policy() != ValidationPolicy.RECORD_QUARANTINE && sink.total() > 0) || !completed) {
            st = ValidationReport.Status.INVALID;
        } else if (quarantined > 0) {
            st = ValidationReport.Status.VALID_WITH_REJECTS;
        } else {
            st = ValidationReport.Status.VALID;
        }
        ValidationReport.DocumentValidation dv;
        if (!sel.isDocument()) {
            dv = ValidationReport.DocumentValidation.NOT_ASSESSED;
        } else if (failure != null) {
            dv = ValidationReport.DocumentValidation.INCOMPLETE;
        } else {
            dv = st == ValidationReport.Status.VALID ? ValidationReport.DocumentValidation.VALID : ValidationReport.DocumentValidation.INVALID;
        }
        return new ValidationReport(st, dv, completed && failure == null, seen, valid, quarantined, sink.errors(),
                sink.limitReached() || quarantineLimit, "native:NP-1", failure, hw);
    }

    private static boolean step(XmlCursor c, XmlName a) {
        return a.localName().isEmpty() || (c.localName().equals(a.localName()) && c.namespaceUri().equals(a.namespaceUri()));
    }

    /** Feeds the subtree at the current START_ELEMENT through its END_ELEMENT. */
    static void subtree(XmlCursor c, RecordValidator v) {
        v.start();
        int d = 1;
        while (d > 0) {
            switch (c.next()) {
                case START_ELEMENT -> {
                    d++;
                    v.start();
                }
                case END_ELEMENT -> {
                    d--;
                    v.end();
                }
                case TEXT, CDATA -> v.text();
                default -> {
                }
            }
        }
    }

    /** After a rejection inside a record at document depth {@code depth}: consume through the record's END_ELEMENT. */
    static void skipRest(XmlCursor c, int depth) {
        if (c.event() == XmlEvent.END_ELEMENT && c.depth() == depth) {
            return;
        }
        for (;;) {
            XmlEvent e = c.next();
            if (e == XmlEvent.END_ELEMENT && c.depth() == depth) {
                return;
            }
        }
    }
}
