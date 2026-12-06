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
package io.github.xmlith.pipeline;

import java.nio.file.Path;
import java.util.Objects;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RunControl;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.ValidationOptions;

/**
 * Options of one pipeline run (immutable).
 *
 * @param publication STAGED (default) or PROVISIONAL
 * @param schema native record validation fused into the traversal, or null
 * @param validation policy of the native validation
 * @param documentValidator provider document validation as an explicit pre-pass (STAGED only), or null
 * @param bindings variable values of the plan's expressions
 * @param maxStagedBytes in-memory staging bound for stream targets
 * @param stagingDirectory stage stream output in a temporary file here instead of memory, and spool large two-pass
 *     snapshots here (default: the JVM temporary directory), or null. File targets always stage beside the target.
 * @param maxOutputBytes output bound of the engine writers (JSON, NDJSON, CSV, XML records, rewrite): every byte
 *     produced counts and the limit is enforced before output grows; caller record sinks are not bounded
 * @param maxSnapshotBytes heap bound of the immutable source snapshot of a two-pass (provider pre-pass) run; larger
 *     inputs are spooled to a private file
 * @param maxSourceSpoolBytes bound of the private engine-owned source spool of a BATCH or two-pass run (default 1 GiB);
 * the effective bound is also limited by the engine's maxInputBytes and the usable space of the staging
 *     file system. Raise it explicitly for larger BATCH inputs
 * @param parallel parallel record execution; {@code workers = 1} (default) is sequential. Ineligible plans
 *     and inputs fall back to the sequential path; the report's {@code execution} says which ran and why
 * @param control cooperative cancellation, or null
 */
public record PipelineOptions(Publication publication, RecordSchema schema, ValidationOptions validation,
        DocumentValidator documentValidator, Bindings bindings, long maxStagedBytes, Path stagingDirectory, long maxOutputBytes,
        long maxSnapshotBytes, long maxSourceSpoolBytes, ParallelOptions parallel, RunControl control) {

    public PipelineOptions {
        Objects.requireNonNull(publication, "publication");
        Objects.requireNonNull(validation, "validation");
        Objects.requireNonNull(bindings, "bindings");
        Objects.requireNonNull(parallel, "parallel");
        if (maxStagedBytes <= 0 || maxOutputBytes <= 0 || maxSnapshotBytes < 0 || maxSourceSpoolBytes <= 0) {
            throw new IllegalArgumentException("limits must be positive");
        }
    }

    public static PipelineOptions staged() {
        return new PipelineOptions(Publication.STAGED, null, ValidationOptions.failFast(), null, Bindings.none(), 256L << 20, null,
                4L << 30, 64L << 20, 1L << 30, ParallelOptions.sequential(), null);
    }

    public static PipelineOptions provisional() {
        return staged().withPublication(Publication.PROVISIONAL);
    }

    private PipelineOptions with(Publication p, RecordSchema s, ValidationOptions v, DocumentValidator d, Bindings b, long staged,
            Path dir, long out, long snap, long spool, ParallelOptions par, RunControl c) {
        return new PipelineOptions(p, s, v, d, b, staged, dir, out, snap, spool, par, c);
    }

    public PipelineOptions withPublication(Publication p) {
        return with(p, schema, validation, documentValidator, bindings, maxStagedBytes, stagingDirectory, maxOutputBytes,
                maxSnapshotBytes, maxSourceSpoolBytes, parallel, control);
    }

    /** Native record validation (record transforms: the plan's records; rewrites: the whole document). */
    public PipelineOptions validate(RecordSchema s, ValidationOptions v) {
        return with(publication, Objects.requireNonNull(s), Objects.requireNonNull(v), documentValidator, bindings, maxStagedBytes,
                stagingDirectory, maxOutputBytes, maxSnapshotBytes, maxSourceSpoolBytes, parallel, control);
    }

    /** Full-document provider validation before the native pass (explicit PROVIDER_PREPASS). */
    public PipelineOptions validateDocument(DocumentValidator d) {
        return with(publication, schema, validation, Objects.requireNonNull(d), bindings, maxStagedBytes, stagingDirectory,
                maxOutputBytes, maxSnapshotBytes, maxSourceSpoolBytes, parallel, control);
    }

    public PipelineOptions withBindings(Bindings b) {
        return with(publication, schema, validation, documentValidator, Objects.requireNonNull(b), maxStagedBytes, stagingDirectory,
                maxOutputBytes, maxSnapshotBytes, maxSourceSpoolBytes, parallel, control);
    }

    public PipelineOptions withMaxStagedBytes(long v) {
        return with(publication, schema, validation, documentValidator, bindings, v, stagingDirectory, maxOutputBytes, maxSnapshotBytes, maxSourceSpoolBytes,
                parallel, control);
    }

    public PipelineOptions withStagingDirectory(Path d) {
        return with(publication, schema, validation, documentValidator, bindings, maxStagedBytes, Objects.requireNonNull(d),
                maxOutputBytes, maxSnapshotBytes, maxSourceSpoolBytes, parallel, control);
    }

    public PipelineOptions withMaxOutputBytes(long v) {
        return with(publication, schema, validation, documentValidator, bindings, maxStagedBytes, stagingDirectory, v, maxSnapshotBytes, maxSourceSpoolBytes,
                parallel, control);
    }

    public PipelineOptions withMaxSnapshotBytes(long v) {
        return with(publication, schema, validation, documentValidator, bindings, maxStagedBytes, stagingDirectory, maxOutputBytes, v,
                maxSourceSpoolBytes, parallel, control);
    }

    /** Bound of the engine-owned source spool (BATCH and two-pass runs). */
    public PipelineOptions withMaxSourceSpoolBytes(long v) {
        return with(publication, schema, validation, documentValidator, bindings, maxStagedBytes, stagingDirectory, maxOutputBytes,
                maxSnapshotBytes, v, parallel, control);
    }

    /** Parallel record execution; ordered output unless {@code ParallelOptions.unordered()}. */
    public PipelineOptions parallel(ParallelOptions p) {
        return with(publication, schema, validation, documentValidator, bindings, maxStagedBytes, stagingDirectory, maxOutputBytes,
                maxSnapshotBytes, maxSourceSpoolBytes, Objects.requireNonNull(p), control);
    }

    /** Cooperative cancellation of the run. */
    public PipelineOptions withControl(RunControl c) {
        return with(publication, schema, validation, documentValidator, bindings, maxStagedBytes, stagingDirectory, maxOutputBytes,
                maxSnapshotBytes, maxSourceSpoolBytes, parallel, Objects.requireNonNull(c));
    }
}
