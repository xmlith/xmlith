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
package io.github.xmlith.validate;

/**
 * Schema compilation bounds. Exceeding any bound fails compilation with
 * {@link io.github.xmlith.XmlErrorCode#SCHEMA_LIMIT}; nothing is truncated.
 */
public record SchemaLimits(int maxDocuments, long maxDocumentBytes, long maxTotalBytes, int maxResolutionDepth,
                           int maxComponents, int maxParticlesPerModel, int maxTransitionsPerModel, long maxTotalTransitions,
                           int maxEnumerationValues, int maxNestingDepth, int maxLiteralLength) {
    public SchemaLimits {
        if (maxDocuments < 1 || maxDocumentBytes < 1 || maxTotalBytes < 1 || maxResolutionDepth < 0 || maxComponents < 1
                || maxParticlesPerModel < 1 || maxTransitionsPerModel < 1 || maxTotalTransitions < 1 || maxEnumerationValues < 1
                || maxNestingDepth < 4 || maxLiteralLength < 1) {
            throw new IllegalArgumentException("invalid schema limits");
        }
    }

    public static SchemaLimits defaults() {
        return new SchemaLimits(64, 4L << 20, 16L << 20, 16, 10_000, 4_096, 65_536, 1_000_000, 10_000, 64, 4_096);
    }

    public SchemaLimits withMaxDocuments(int v) {
        return new SchemaLimits(v, maxDocumentBytes, maxTotalBytes, maxResolutionDepth, maxComponents, maxParticlesPerModel,
                maxTransitionsPerModel, maxTotalTransitions, maxEnumerationValues, maxNestingDepth, maxLiteralLength);
    }

    public SchemaLimits withMaxDocumentBytes(long v) {
        return new SchemaLimits(maxDocuments, v, maxTotalBytes, maxResolutionDepth, maxComponents, maxParticlesPerModel,
                maxTransitionsPerModel, maxTotalTransitions, maxEnumerationValues, maxNestingDepth, maxLiteralLength);
    }

    public SchemaLimits withMaxTotalBytes(long v) {
        return new SchemaLimits(maxDocuments, maxDocumentBytes, v, maxResolutionDepth, maxComponents, maxParticlesPerModel,
                maxTransitionsPerModel, maxTotalTransitions, maxEnumerationValues, maxNestingDepth, maxLiteralLength);
    }

    public SchemaLimits withMaxResolutionDepth(int v) {
        return new SchemaLimits(maxDocuments, maxDocumentBytes, maxTotalBytes, v, maxComponents, maxParticlesPerModel,
                maxTransitionsPerModel, maxTotalTransitions, maxEnumerationValues, maxNestingDepth, maxLiteralLength);
    }

    public SchemaLimits withMaxComponents(int v) {
        return new SchemaLimits(maxDocuments, maxDocumentBytes, maxTotalBytes, maxResolutionDepth, v, maxParticlesPerModel,
                maxTransitionsPerModel, maxTotalTransitions, maxEnumerationValues, maxNestingDepth, maxLiteralLength);
    }

    public SchemaLimits withMaxParticlesPerModel(int v) {
        return new SchemaLimits(maxDocuments, maxDocumentBytes, maxTotalBytes, maxResolutionDepth, maxComponents, v,
                maxTransitionsPerModel, maxTotalTransitions, maxEnumerationValues, maxNestingDepth, maxLiteralLength);
    }

    public SchemaLimits withMaxTransitionsPerModel(int v) {
        return new SchemaLimits(maxDocuments, maxDocumentBytes, maxTotalBytes, maxResolutionDepth, maxComponents, maxParticlesPerModel,
                v, maxTotalTransitions, maxEnumerationValues, maxNestingDepth, maxLiteralLength);
    }

    public SchemaLimits withMaxEnumerationValues(int v) {
        return new SchemaLimits(maxDocuments, maxDocumentBytes, maxTotalBytes, maxResolutionDepth, maxComponents, maxParticlesPerModel,
                maxTransitionsPerModel, maxTotalTransitions, v, maxNestingDepth, maxLiteralLength);
    }

    public SchemaLimits withMaxNestingDepth(int v) {
        return new SchemaLimits(maxDocuments, maxDocumentBytes, maxTotalBytes, maxResolutionDepth, maxComponents, maxParticlesPerModel,
                maxTransitionsPerModel, maxTotalTransitions, maxEnumerationValues, v, maxLiteralLength);
    }
}
