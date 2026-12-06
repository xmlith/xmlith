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
package io.github.xmlith.jdbc;

/** The JDBC compatibility suite against PostgreSQL 17.6 (also covered in depth by the Jdbc*Test classes). */
class PostgresCompatibilityTest extends CompatibilitySuite {
    private final Db db = new Db.Postgres();

    @Override
    Db db() {
        return db;
    }

    /**
     * A BEFORE INSERT trigger that suppresses a row (returns NULL) breaks the documented trigger assumption; the
     * server reports update count 0 and the sink fails closed: the group is rolled back, no marker, no partial rows.
     */
    @org.junit.jupiter.api.Test
    void suppressingTriggerFailsClosed(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        String fn = db().name("drop3");
        db().exec("CREATE FUNCTION " + db().q(fn) + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.id = 3 THEN RETURN NULL; "
                + "END IF; RETURN NEW; END $$");
        db().exec("CREATE TRIGGER " + db().q(db().name("trg")) + " BEFORE INSERT ON " + db().q(table) + " FOR EACH ROW EXECUTE FUNCTION "
                + db().q(fn) + "()");
        Tracking src = new Tracking(db().source("xmlith-pg-trigger"));
        io.github.xmlith.pipeline.BatchReport r = Support.batches(feed(dir), dir.resolve("ck"), new JdbcTypedSink(options(src, table)
                .idempotentBatches(marker)), 2);
        org.junit.jupiter.api.Assertions.assertFalse(r.complete());
        org.junit.jupiter.api.Assertions.assertEquals(io.github.xmlith.XmlErrorCode.OUTPUT_COMMIT_FAILED, r.failure().code(),
                r.failure().getMessage());
        org.junit.jupiter.api.Assertions.assertEquals(0, r.lastCommittedBatch(), "batch 0 (ids 1, 2) committed; batch 1 holds id 3");
        org.junit.jupiter.api.Assertions.assertEquals(2, rows(table), "no partial rows of the failed group");
        org.junit.jupiter.api.Assertions.assertEquals(1, markers(marker), "no marker for the failed group");
        noLeaks(src, "xmlith-pg-trigger");
        evidence("suppressing BEFORE INSERT trigger: " + r.failure().getMessage());
    }
}
