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

import io.github.xmlith.XmlEvent;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.internal.RecordValidator;
import io.github.xmlith.transform.RecordHook;

/**
 * Adapts the native validator to the transform executor's record hook: every event of every record goes
 * to the validator in the same traversal. RECORD_QUARANTINE rejections exclude the record; FAIL_FAST and error-limit
 * stops propagate ({@link RecordValidator.Stop}); COLLECT_BOUNDED records with errors are excluded and fail the commit.
 */
public final class ValidationHook implements RecordHook {
    private final RecordSchema.Session session;
    private final RecordValidator v;
    private final boolean document;
    private boolean active;
    private boolean rejectedRecord;
    public long seen;
    public long valid;
    public long quarantined;
    public long invalid;

    public ValidationHook(RecordSchema.Session session, boolean document) {
        this.session = session;
        this.v = session.validator();
        this.document = document;
    }

    @Override
    public void beginRecord(String namespaceUri, String localName, long ordinal) {
        seen++;
        rejectedRecord = false;
        active = true;
        try {
            if (document) {
                v.beginDocument();
            } else {
                v.beginRecord(namespaceUri, localName, ordinal + 1);
            }
        } catch (RecordValidator.Rejected r) {
            rejectedRecord = true;
            active = false;
        }
    }

    @Override
    public void event(XmlEvent e) {
        if (!active) {
            return;
        }
        try {
            switch (e) {
                case START_ELEMENT -> v.start();
                case END_ELEMENT -> v.end();
                case TEXT, CDATA -> v.text();
                default -> {
                }
            }
        } catch (RecordValidator.Rejected r) {
            rejectedRecord = true;
            active = false;
        }
    }

    @Override
    public boolean endRecord() {
        active = false;
        if (rejectedRecord) {
            quarantined++;
            v.reset();
            return false;
        }
        if (v.recordErrors() > 0) {
            invalid++;
            v.reset();
            return false;
        }
        valid++;
        return true;
    }

    public RecordSchema.Session session() {
        return session;
    }
}
