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
/**
 * Optional JDBC adapter for typed batches: {@link io.github.xmlith.jdbc.JdbcTypedSink} writes the typed
 * batches of a record transform into an existing PostgreSQL table with prepared, natively typed inserts, in one of three
 * delivery profiles (STAGED document transaction, at-least-once batches, idempotent batches with a marker table).
 * Uses {@code java.sql}/{@code javax.sql} only; the JDBC driver is supplied by the caller. See
 * {@code docs/integrations/jdbc.md}.
 */
package io.github.xmlith.jdbc;
