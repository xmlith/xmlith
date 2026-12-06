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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;

/** The executeBatch update-count contract of {@link JdbcTypedSink} (no database needed). */
class UpdateCountTest {
    static void ok(int... counts) {
        assertDoesNotThrow(() -> JdbcTypedSink.checkUpdateCounts(counts, counts.length, 7));
    }

    static SQLException bad(int expected, int... counts) {
        return assertThrows(SQLException.class, () -> JdbcTypedSink.checkUpdateCounts(counts, expected, 7));
    }

    @Test
    void oneRowPerInsertOrNoInfo() {
        ok(1);
        ok(1, 1, 1);
        ok(Statement.SUCCESS_NO_INFO, Statement.SUCCESS_NO_INFO);
        ok(1, Statement.SUCCESS_NO_INFO);
    }

    @Test
    void contradictionsFailClosed() {
        SQLException zero = bad(3, 1, 0, 1);
        assertInstanceOf(JdbcTypedSink.UpdateCountViolation.class, zero);
        assertTrue(zero.getMessage().contains("1 of 3 batched inserts of batch 7 affected no row"), zero.getMessage());
        assertInstanceOf(JdbcTypedSink.UpdateCountViolation.class, bad(1, 2), "more than one row for one INSERT ... VALUES");
        assertInstanceOf(JdbcTypedSink.UpdateCountViolation.class, bad(2, 1), "a missing count");
        assertInstanceOf(JdbcTypedSink.UpdateCountViolation.class, bad(1, 1, 1), "an extra count");
        assertInstanceOf(JdbcTypedSink.UpdateCountViolation.class, assertThrows(SQLException.class,
                () -> JdbcTypedSink.checkUpdateCounts(null, 1, 7)));
        SQLException failed = bad(2, 1, Statement.EXECUTE_FAILED);
        assertEquals("XX000", failed.getSQLState());
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_FAILED, JdbcTypedSink.io("cannot insert", zero).code(), "reported as a failed commit");
        assertEquals(XmlErrorCode.SINK_IO_ERROR, JdbcTypedSink.io("cannot insert", failed).code());
    }
}
