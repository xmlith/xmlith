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

/** Counters of one gzip source, filled while it is read (compressed, decompressed bytes, members). */
public final class GzipStats {
    volatile long compressed;
    volatile long decompressed;
    volatile int members;

    public long compressedBytes() {
        return compressed;
    }

    public long decompressedBytes() {
        return decompressed;
    }

    public int members() {
        return members;
    }

    /** Engine use: records progress. */
    public void update(long compressedBytes, long decompressedBytes, int membersRead) {
        this.compressed = compressedBytes;
        this.decompressed = decompressedBytes;
        this.members = membersRead;
    }

    @Override
    public String toString() {
        return "GzipStats{compressed=" + compressed + ", decompressed=" + decompressed + ", members=" + members + '}';
    }
}
