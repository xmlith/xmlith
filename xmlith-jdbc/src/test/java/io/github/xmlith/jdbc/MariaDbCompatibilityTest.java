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

/** The JDBC compatibility suite against MariaDB 11.8.10 through MariaDB Connector/J 3.5.11. */
@org.junit.jupiter.api.Tag("jdbc-matrix") // container database: run with -Dsurefire.excludedGroups=spi-gap (docs/integrations/jdbc.md)
class MariaDbCompatibilityTest extends CompatibilitySuite {
    private final Db db = new Db.MariaDb();

    @Override
    Db db() {
        return db;
    }

    /** MySQL-family specific: rows and markers must commit atomically and invalid values must not be clamped. */
    @org.junit.jupiter.api.Test
    void transactionalEngineAndStrictModeAreRequired() throws Exception {
        requireInnoDbAndStrictMode();
    }
}
