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
package io.github.xmlith.transform;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import org.junit.jupiter.api.Test;

/**
 * Migration boundary: the engine identity (product and version) is part of every plan's cache key and therefore of
 * the batch run identity. Checkpoints, manifests and database markers written by a build with another engine identity
 * (including builds before the io.github.xmlith rename) are refused on resume with CHECKPOINT_MISMATCH, never resumed
 * (the refusal itself is covered by BatchCheckpointTest's changed-plan case).
 */
class EngineIdentityTest {
    @Test
    void planCacheKeyCarriesTheEngineIdentity() {
        TransformPlan plan = Transform.records("/a/b", Namespaces.none()).required("id", "@id", FieldType.LONG).toNdjson();
        assertTrue(TransformPlan.ENGINE.startsWith("xmlith/") && TransformPlan.ENGINE.endsWith(" transform-v1"), TransformPlan.ENGINE);
        assertTrue(plan.cacheKey().startsWith(TransformPlan.ENGINE + "|"), plan.cacheKey());
    }
}
