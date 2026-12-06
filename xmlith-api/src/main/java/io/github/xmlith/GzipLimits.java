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
package io.github.xmlith;

/**
 * Bounds of a gzip source, enforced while decompressing, before bytes reach the parser.
 *
 * @param maxCompressedBytes compressed bytes read
 * @param maxDecompressedBytes decompressed bytes produced (0 = the engine's maxInputBytes, which applies anyway)
 * @param maxExpansionRatio decompressed / compressed, checked once 1 MiB has been produced
 * @param maxMembers concatenated gzip members
 * @param maxHeaderFieldBytes FEXTRA, FNAME and FCOMMENT length each
 */
public record GzipLimits(long maxCompressedBytes, long maxDecompressedBytes, int maxExpansionRatio, int maxMembers, int maxHeaderFieldBytes) {
    public GzipLimits {
        if (maxCompressedBytes < 1 || maxDecompressedBytes < 0 || maxExpansionRatio < 1 || maxMembers < 1 || maxHeaderFieldBytes < 0) {
            throw new IllegalArgumentException("invalid gzip limits");
        }
    }

    /** 256 MiB compressed, the engine's input limit decompressed, 200:1, 1,024 members, 64 KiB header fields. */
    public static GzipLimits secureDefaults() {
        return new GzipLimits(256L << 20, 0, 200, 1024, 64 * 1024);
    }

    public GzipLimits withMaxCompressedBytes(long v) {
        return new GzipLimits(v, maxDecompressedBytes, maxExpansionRatio, maxMembers, maxHeaderFieldBytes);
    }

    public GzipLimits withMaxDecompressedBytes(long v) {
        return new GzipLimits(maxCompressedBytes, v, maxExpansionRatio, maxMembers, maxHeaderFieldBytes);
    }

    public GzipLimits withMaxExpansionRatio(int v) {
        return new GzipLimits(maxCompressedBytes, maxDecompressedBytes, v, maxMembers, maxHeaderFieldBytes);
    }
}
