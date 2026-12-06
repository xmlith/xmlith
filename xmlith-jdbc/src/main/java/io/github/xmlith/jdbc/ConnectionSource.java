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

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * Opens a new JDBC connection for the sink. The caller selects the driver and the database; the sink owns
 * every connection it obtains here and closes it on every path. A <em>fresh</em> connection is opened for each
 * reconciliation query, so a broken run connection never decides whether a batch is committed. Implementations must
 * return a new physical or pooled connection on every call (never a shared one).
 */
@FunctionalInterface
public interface ConnectionSource {
    Connection open() throws SQLException;

    /** Connections from a {@link DataSource} ({@code getConnection()}). */
    static ConnectionSource of(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        return dataSource::getConnection;
    }
}
