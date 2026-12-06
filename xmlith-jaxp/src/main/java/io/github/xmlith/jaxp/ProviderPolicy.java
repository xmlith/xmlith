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
package io.github.xmlith.jaxp;

import java.util.Objects;
import io.github.xmlith.XmlLimits;

/**
 * Immutable security and resource policy of a provider. There is no switch that enables external
 * resources, extension functions or secondary output: every provider route denies them. The one explicit, approved
 * offline resolution policy is {@link Builder#stylesheetModules(Path)}: {@code xsl:import}/{@code xsl:include}
 * of files inside one approved directory (no escape by {@code ..} or symbolic links, size-bounded, parsed by the native
 * secure parser); everything else (documents, text, collections, network) stays denied. The limits bound what the
 * bridge controls (native parse, materialized nodes and characters, expression and stylesheet size, output and result
 * size). Memory and CPU used inside the provider are outside Xmlith's native budget and are not hard-limited
 * ({@code docs/interop/xpath-xslt.md}).
 */
public final class ProviderPolicy {
    private static final long MIB = 1024L * 1024L;

    private final XmlLimits inputLimits;
    private final long maxStylesheetBytes;
    private final long maxNodes;
    private final long maxChars;
    private final int maxDomDepth;
    private final int maxExpressionChars;
    private final int maxExpressionNesting;
    private final int xpathGroupLimit;
    private final int xpathOperatorLimit;
    private final int xpathTotalOperatorLimit;
    private final long maxOutputBytes;
    private final int maxResultItems;
    private final long maxResultChars;
    private final int maxMessages;
    private final int maxMessageChars;
    private final long maxRetainedMessageChars;
    private final int maxParameters;
    private final long maxParameterChars;
    private final java.nio.file.Path stylesheetModuleRoot;
    private final int maxStylesheetModules;

    private ProviderPolicy(Builder b) {
        this.inputLimits = b.inputLimits;
        this.maxStylesheetBytes = b.maxStylesheetBytes;
        this.maxNodes = b.maxNodes;
        this.maxChars = b.maxChars;
        this.maxDomDepth = b.maxDomDepth;
        this.maxExpressionChars = b.maxExpressionChars;
        this.maxExpressionNesting = b.maxExpressionNesting;
        this.xpathGroupLimit = b.xpathGroupLimit;
        this.xpathOperatorLimit = b.xpathOperatorLimit;
        this.xpathTotalOperatorLimit = b.xpathTotalOperatorLimit;
        this.maxOutputBytes = b.maxOutputBytes;
        this.maxResultItems = b.maxResultItems;
        this.maxResultChars = b.maxResultChars;
        this.maxMessages = b.maxMessages;
        this.maxMessageChars = b.maxMessageChars;
        this.maxRetainedMessageChars = b.maxRetainedMessageChars;
        this.maxParameters = b.maxParameters;
        this.maxParameterChars = b.maxParameterChars;
        this.stylesheetModuleRoot = b.stylesheetModuleRoot;
        this.maxStylesheetModules = b.maxStylesheetModules;
    }

    /** The approved directory for stylesheet modules (real path), or null: every {@code xsl:import/include} is denied. */
    public java.nio.file.Path stylesheetModuleRoot() { return stylesheetModuleRoot; }

    /** Maximum stylesheet modules resolved for one compilation (default 64). */
    public int maxStylesheetModules() { return maxStylesheetModules; }

    /** Deny-all resolution, extension functions off, the defaults below. */
    public static ProviderPolicy secureDefaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Native secure-parser limits for input documents (default {@link XmlLimits#secureDefaults()}). */
    public XmlLimits inputLimits() { return inputLimits; }

    /** Maximum stylesheet bytes read by the native parser (default 1 MiB). */
    public long maxStylesheetBytes() { return maxStylesheetBytes; }

    /** Maximum materialized nodes per document or stylesheet: elements, attributes, namespace declarations, text,
     *  comments, processing instructions (default 5,000,000). */
    public long maxNodes() { return maxNodes; }

    /** Maximum materialized characters per document or stylesheet: names excluded, values and text included
     *  (default 64 Mi). */
    public long maxChars() { return maxChars; }

    /** Maximum element depth of caller-supplied DOM input (native input is bounded by
     *  {@link XmlLimits#maxDepth()}); default 256. */
    public int maxDomDepth() { return maxDomDepth; }

    /** Maximum characters of one XPath expression (default 16,384). */
    public int maxExpressionChars() { return maxExpressionChars; }

    /** Maximum lexical nesting of brackets in an expression or stylesheet attribute value (default 64). */
    public int maxExpressionNesting() { return maxExpressionNesting; }

    /** JDK {@code jdk.xml.xpathExprGrpLimit} per expression (default 10, the JDK default). */
    public int xpathGroupLimit() { return xpathGroupLimit; }

    /** JDK {@code jdk.xml.xpathExprOpLimit} per expression (default 100, the JDK default). */
    public int xpathOperatorLimit() { return xpathOperatorLimit; }

    /** JDK {@code jdk.xml.xpathTotalOpLimit} per stylesheet (default 10,000, the JDK default). */
    public int xpathTotalOperatorLimit() { return xpathTotalOperatorLimit; }

    /** Maximum serialized transformation output bytes; also the in-memory staging bound for stream targets
     *  (default 64 MiB). */
    public long maxOutputBytes() { return maxOutputBytes; }

    /** Maximum items in an XPath node-list result (default 100,000). */
    public int maxResultItems() { return maxResultItems; }

    /** Maximum characters of XPath result values (default 16 Mi). */
    public long maxResultChars() { return maxResultChars; }

    /** Maximum xsl:message texts kept in a {@link TransformResult} (default 64; later ones are counted only). */
    public int maxMessages() { return maxMessages; }

    /**
     * Maximum characters kept of one diagnostic message (xsl:message text, provider error text) in a
     * {@link TransformResult} (default 8,192). Longer messages are truncated on a code-point boundary and
     * {@link TransformResult#messagesTruncated()} is set. Bounds the retained copies only: the provider has already built
     * the message (and its own diagnostics) in memory before the bridge's callback sees it.
     */
    public int maxMessageChars() { return maxMessageChars; }

    /**
     * Maximum characters kept over all messages of one transformation (default 65,536); once reached, later messages are
     * counted in {@link TransformResult#messageCount()} but not kept, and {@link TransformResult#messagesTruncated()} is
     * set. Never fails the transformation (messages are diagnostics, not output).
     */
    public long maxRetainedMessageChars() { return maxRetainedMessageChars; }

    /** Maximum bound parameters (XPath variables or stylesheet parameters) per evaluation (default 1,024). */
    public int maxParameters() { return maxParameters; }

    /** Maximum characters over all parameter names and string values per evaluation (default 4 Mi). */
    public long maxParameterChars() { return maxParameterChars; }

    @Override
    public String toString() {
        return "ProviderPolicy[resolution=" + (stylesheetModuleRoot == null ? "DENY_ALL" : "DENY_ALL except stylesheet modules under "
                + stylesheetModuleRoot) + ", extensions=DENIED, secondaryOutput=DENIED, input=" + inputLimits
                + ", maxStylesheetBytes=" + maxStylesheetBytes + ", maxNodes=" + maxNodes + ", maxChars=" + maxChars
                + ", maxDomDepth=" + maxDomDepth + ", maxExpressionChars=" + maxExpressionChars + ", maxExpressionNesting="
                + maxExpressionNesting + ", xpathGroupLimit=" + xpathGroupLimit + ", xpathOperatorLimit=" + xpathOperatorLimit
                + ", xpathTotalOperatorLimit=" + xpathTotalOperatorLimit + ", maxOutputBytes=" + maxOutputBytes
                + ", maxResultItems=" + maxResultItems + ", maxResultChars=" + maxResultChars + ", maxMessages=" + maxMessages
                + ", maxMessageChars=" + maxMessageChars + ", maxRetainedMessageChars=" + maxRetainedMessageChars
                + ", maxParameters=" + maxParameters + ", maxParameterChars=" + maxParameterChars + "]";
    }

    public static final class Builder {
        private XmlLimits inputLimits = XmlLimits.secureDefaults();
        private long maxStylesheetBytes = MIB;
        private long maxNodes = 5_000_000L;
        private long maxChars = 64 * MIB;
        private int maxDomDepth = 256;
        private int maxExpressionChars = 16_384;
        private int maxExpressionNesting = 64;
        private int xpathGroupLimit = 10;
        private int xpathOperatorLimit = 100;
        private int xpathTotalOperatorLimit = 10_000;
        private long maxOutputBytes = 64 * MIB;
        private int maxResultItems = 100_000;
        private long maxResultChars = 16 * MIB;
        private int maxMessages = 64;
        private int maxMessageChars = 8_192;
        private long maxRetainedMessageChars = 65_536;
        private int maxParameters = 1_024;
        private long maxParameterChars = 4 * MIB;
        private java.nio.file.Path stylesheetModuleRoot;
        private int maxStylesheetModules = 64;

        private Builder() {
        }

        /**
         * Approves {@code xsl:import}/{@code xsl:include} of files inside {@code root} (an existing directory; its real path
         * is used). Relative hrefs resolve against the including module (the main stylesheet: against {@code root});
         * {@code file:} URIs must also lie inside {@code root}; other schemes, escapes and oversized files are denied.
         * <p>
         * Trust boundary: the root, every directory a module is read from, and every ancestor of the root
         * up to the file-system root must be trusted - owned by the process user or root and not writable by group or
         * others (POSIX); an ancestor may also be group/other-writable with the sticky bit set (such as {@code /tmp}).
         * Otherwise this method, and later every resolution, refuse. Resolution from a directory hierarchy that an
         * untrusted user can write is <b>not supported</b>: Java cannot open a file relative to a verified directory
         * handle, so a writer of the tree (the process user or root) could swap files or links between check and read  -
         * the checks are not race-free against them. Without POSIX attributes (Windows: NOT_RUN) only the ownership of the
         * root and the directories below it is checked, ancestors are not, and ACLs are not inspected: such hosts must keep
         * the hierarchy trusted themselves. Every acquisition stays
         * bounded ({@code maxStylesheetModules}, {@code maxStylesheetBytes}); without this call resolution is deny-all.
         *
         * @throws IllegalArgumentException if {@code root} does not exist, is not a directory, or it or an ancestor is not
         *     trusted
         */
        public Builder stylesheetModules(java.nio.file.Path root) {
            try {
                java.nio.file.Path r = Objects.requireNonNull(root, "root").toRealPath();
                if (!java.nio.file.Files.isDirectory(r)) {
                    throw new IllegalArgumentException("stylesheet module root is not a directory: " + root);
                }
                String untrusted = io.github.xmlith.jaxp.spi.ModuleAccess.untrusted(r);
                if (untrusted == null) {
                    untrusted = io.github.xmlith.jaxp.spi.ModuleAccess.untrustedAncestor(r);
                }
                if (untrusted != null) {
                    throw new IllegalArgumentException("stylesheet module root is not a trusted directory (" + untrusted
                            + "): " + root);
                }
                stylesheetModuleRoot = r;
            } catch (java.io.IOException e) {
                throw new IllegalArgumentException("stylesheet module root does not exist: " + root, e);
            }
            return this;
        }

        public Builder maxStylesheetModules(int v) { maxStylesheetModules = (int) positive(v, "maxStylesheetModules"); return this; }

        public Builder inputLimits(XmlLimits v) { inputLimits = Objects.requireNonNull(v, "inputLimits"); return this; }
        public Builder maxStylesheetBytes(long v) { maxStylesheetBytes = positive(v, "maxStylesheetBytes"); return this; }
        public Builder maxNodes(long v) { maxNodes = positive(v, "maxNodes"); return this; }
        public Builder maxChars(long v) { maxChars = positive(v, "maxChars"); return this; }
        public Builder maxDomDepth(int v) { maxDomDepth = (int) positive(v, "maxDomDepth"); return this; }
        public Builder maxExpressionChars(int v) { maxExpressionChars = (int) positive(v, "maxExpressionChars"); return this; }
        public Builder maxExpressionNesting(int v) { maxExpressionNesting = (int) positive(v, "maxExpressionNesting"); return this; }
        public Builder xpathGroupLimit(int v) { xpathGroupLimit = (int) positive(v, "xpathGroupLimit"); return this; }
        public Builder xpathOperatorLimit(int v) { xpathOperatorLimit = (int) positive(v, "xpathOperatorLimit"); return this; }
        public Builder xpathTotalOperatorLimit(int v) { xpathTotalOperatorLimit = (int) positive(v, "xpathTotalOperatorLimit"); return this; }
        public Builder maxOutputBytes(long v) { maxOutputBytes = positive(v, "maxOutputBytes"); return this; }
        public Builder maxResultItems(int v) { maxResultItems = (int) positive(v, "maxResultItems"); return this; }
        public Builder maxResultChars(long v) { maxResultChars = positive(v, "maxResultChars"); return this; }
        public Builder maxMessages(int v) { maxMessages = (int) nonNegative(v, "maxMessages"); return this; }
        public Builder maxMessageChars(int v) { maxMessageChars = (int) nonNegative(v, "maxMessageChars"); return this; }
        public Builder maxRetainedMessageChars(long v) { maxRetainedMessageChars = nonNegative(v, "maxRetainedMessageChars"); return this; }
        public Builder maxParameters(int v) { maxParameters = (int) nonNegative(v, "maxParameters"); return this; }
        public Builder maxParameterChars(long v) { maxParameterChars = nonNegative(v, "maxParameterChars"); return this; }

        public ProviderPolicy build() {
            return new ProviderPolicy(this);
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
