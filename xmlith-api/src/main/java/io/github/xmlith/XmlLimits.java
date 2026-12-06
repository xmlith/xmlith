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
 * Immutable resource limits. Limits are enforced on every parsing path. Byte
 * limits are {@code long}; exceeding any limit fails with
 * {@link XmlErrorCategory#LIMIT_EXCEEDED} and the configured value in
 * {@link XmlException#limit()}.
 *
 * <p>Only limits that the engine enforces are present. Defaults are initial
 * proposals from the specification, not tuned results.
 */
public final class XmlLimits {
    private static final long MIB = 1024L * 1024L;

    private final long maxInputBytes;
    private final long maxWorkingMemoryBytes;
    private final int maxDepth;
    private final int maxAttributes;
    private final int maxNameLength;
    private final int maxAttributeValueLength;
    private final int maxTextLength;
    private final int maxDistinctNames;
    private final long maxOutputBytes;
    private final long maxRecordBytes;

    private XmlLimits(Builder b) {
        this.maxInputBytes = b.maxInputBytes;
        this.maxWorkingMemoryBytes = b.maxWorkingMemoryBytes;
        this.maxDepth = b.maxDepth;
        this.maxAttributes = b.maxAttributes;
        this.maxNameLength = b.maxNameLength;
        this.maxAttributeValueLength = b.maxAttributeValueLength;
        this.maxTextLength = b.maxTextLength;
        this.maxDistinctNames = b.maxDistinctNames;
        this.maxOutputBytes = b.maxOutputBytes;
        this.maxRecordBytes = b.maxRecordBytes;
    }

    /** Secure-profile defaults. */
    public static XmlLimits secureDefaults() {
        return builder().build();
    }

    /** The large-feed example profile: larger byte budgets, same syntax limits. */
    public static XmlLimits largeFeed() {
        return builder()
                .maxInputBytes(128L * 1024 * MIB)
                .maxWorkingMemoryBytes(256 * MIB)
                .maxOutputBytes(128L * 1024 * MIB)
                .build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.maxInputBytes = maxInputBytes;
        b.maxWorkingMemoryBytes = maxWorkingMemoryBytes;
        b.maxDepth = maxDepth;
        b.maxAttributes = maxAttributes;
        b.maxNameLength = maxNameLength;
        b.maxAttributeValueLength = maxAttributeValueLength;
        b.maxTextLength = maxTextLength;
        b.maxDistinctNames = maxDistinctNames;
        b.maxOutputBytes = maxOutputBytes;
        b.maxRecordBytes = maxRecordBytes;
        return b;
    }

    /** Maximum raw source bytes read. */
    public long maxInputBytes() { return maxInputBytes; }

    /** Engine-managed working memory: input buffer, scratch, symbol table, stacks. */
    public long maxWorkingMemoryBytes() { return maxWorkingMemoryBytes; }

    /** Maximum element nesting depth. */
    public int maxDepth() { return maxDepth; }

    /** Maximum attributes per element, namespace declarations included. */
    public int maxAttributes() { return maxAttributes; }

    /** Maximum length of a qualified name in Unicode code points. */
    public int maxNameLength() { return maxNameLength; }

    /** Maximum normalized attribute value length in UTF-8 bytes. */
    public int maxAttributeValueLength() { return maxAttributeValueLength; }

    /** Maximum logical length in UTF-8 bytes of one text run, CDATA section, comment or PI. */
    public int maxTextLength() { return maxTextLength; }

    /** Maximum distinct names and namespace URIs interned per document. */
    public int maxDistinctNames() { return maxDistinctNames; }

    /** Maximum bytes produced by a writer. */
    public long maxOutputBytes() { return maxOutputBytes; }

    /**
     * Maximum size of one projected record ("record size"), from the first byte of the record's start
     * tag through the last byte of its end tag, including unprojected and filtered-out content. Unit: bytes of the
     * engine's internal UTF-8 stream - equal to input bytes for UTF-8 input; for transcoded byte input and for
     * character (Reader) input it is the UTF-8 length of the decoded characters, because the original byte offsets
     * are not available there.
     */
    public long maxRecordBytes() { return maxRecordBytes; }

    @Override
    public String toString() {
        return "XmlLimits{input=" + maxInputBytes + ", workingMemory=" + maxWorkingMemoryBytes
                + ", depth=" + maxDepth + ", attributes=" + maxAttributes + ", name=" + maxNameLength
                + ", attrValue=" + maxAttributeValueLength + ", text=" + maxTextLength
                + ", distinctNames=" + maxDistinctNames + ", output=" + maxOutputBytes + ", record=" + maxRecordBytes + '}';
    }

    public static final class Builder {
        private long maxInputBytes = 256 * MIB;
        private long maxWorkingMemoryBytes = 64 * MIB;
        private int maxDepth = 256;
        private int maxAttributes = 1024;
        private int maxNameLength = 1024;
        private int maxAttributeValueLength = (int) MIB;
        private int maxTextLength = (int) (16 * MIB);
        private int maxDistinctNames = 65_536;
        private long maxOutputBytes = 256 * MIB;
        private long maxRecordBytes = 16 * MIB;

        private Builder() {
        }

        public Builder maxInputBytes(long v) { maxInputBytes = positive(v, "maxInputBytes"); return this; }
        public Builder maxWorkingMemoryBytes(long v) { maxWorkingMemoryBytes = positive(v, "maxWorkingMemoryBytes"); return this; }
        public Builder maxDepth(int v) { maxDepth = (int) positive(v, "maxDepth"); return this; }
        public Builder maxAttributes(int v) { maxAttributes = (int) nonNegative(v, "maxAttributes"); return this; }
        public Builder maxNameLength(int v) { maxNameLength = (int) positive(v, "maxNameLength"); return this; }
        public Builder maxAttributeValueLength(int v) { maxAttributeValueLength = (int) nonNegative(v, "maxAttributeValueLength"); return this; }
        public Builder maxTextLength(int v) { maxTextLength = (int) nonNegative(v, "maxTextLength"); return this; }
        public Builder maxDistinctNames(int v) { maxDistinctNames = (int) positive(v, "maxDistinctNames"); return this; }
        public Builder maxOutputBytes(long v) { maxOutputBytes = positive(v, "maxOutputBytes"); return this; }
        public Builder maxRecordBytes(long v) { maxRecordBytes = positive(v, "maxRecordBytes"); return this; }

        public XmlLimits build() {
            if (maxWorkingMemoryBytes < 64 * 1024) {
                throw new IllegalArgumentException("maxWorkingMemoryBytes must be at least 64 KiB");
            }
            return new XmlLimits(this);
        }

        private static long positive(long v, String name) {
            if (v <= 0) {
                throw new IllegalArgumentException(name + " must be positive: " + v);
            }
            return v;
        }

        private static long nonNegative(long v, String name) {
            if (v < 0) {
                throw new IllegalArgumentException(name + " must not be negative: " + v);
            }
            return v;
        }
    }
}
