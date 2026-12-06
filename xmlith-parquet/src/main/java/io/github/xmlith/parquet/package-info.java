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
 * <b>EXPERIMENTAL</b> optional Parquet adapter for typed batches: {@link io.github.xmlith.parquet.ParquetTypedSink}
 * (staged single file, durable idempotent parts), {@link io.github.xmlith.parquet.ParquetOptions} and the canonical
 * readback {@link io.github.xmlith.parquet.ParquetReadback}. The backend is the Hadoop-free Hardwood writer, a candidate
 * release (1.1.0.CR1); Hadoop is permanently prohibited. No Hardwood type appears in this package's public
 * API. See {@code docs/integrations/parquet.md}.
 */
package io.github.xmlith.parquet;
