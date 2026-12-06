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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.internal.RewriteCompiler;

/**
 * Builder of a tree-preserving streaming XML rewrite: everything not matched by a rule is copied in order
 * (elements, attributes, namespace declarations, text, CDATA, comments, PIs; mixed content preserved). Rule paths are
 * absolute PathExpr v2 element paths ({@code /} and {@code //}, no predicates); when several rules match one element,
 * removal wins, then the first rename.
 */
public final class RewriteTransform {
    /** One rule (read by the compiler). */
    public record Rule(String kind, String path, String attribute, String newName, String predicate) {
    }

    final Namespaces ns;
    final List<Rule> rules = new ArrayList<>();
    boolean dropComments;
    boolean dropPIs;

    RewriteTransform(Namespaces ns) {
        this.ns = Objects.requireNonNull(ns, "namespaces");
    }

    /** Renames matching elements to {@code qname} (prefix bound in the transform's Namespaces, or unprefixed = no namespace). */
    public RewriteTransform rename(String path, String qname) {
        rules.add(new Rule("rename", path, null, Objects.requireNonNull(qname), null));
        return this;
    }

    /** Removes matching elements with their subtrees. */
    public RewriteTransform remove(String path) {
        rules.add(new Rule("remove", path, null, null, null));
        return this;
    }

    /** Renames attribute {@code attribute} (QName) of matching elements. */
    public RewriteTransform renameAttribute(String path, String attribute, String qname) {
        rules.add(new Rule("renameAttribute", path, Objects.requireNonNull(attribute), Objects.requireNonNull(qname), null));
        return this;
    }

    /** Removes attribute {@code attribute} (QName) of matching elements. */
    public RewriteTransform removeAttribute(String path, String attribute) {
        rules.add(new Rule("removeAttribute", path, Objects.requireNonNull(attribute), null, null));
        return this;
    }

    /**
     * Keeps matching elements only when {@code predicate} (attributes of the element only, evaluated at its start tag)
     * is true; others are removed with their subtrees. Child-value predicates need record buffering and are refused
     * (TRANSFORM_UNSUPPORTED): use a record transform.
     */
    public RewriteTransform filterRecords(String path, String predicate) {
        rules.add(new Rule("filter", path, null, null, Objects.requireNonNull(predicate)));
        return this;
    }

    public RewriteTransform dropComments() {
        dropComments = true;
        return this;
    }

    public RewriteTransform dropProcessingInstructions() {
        dropPIs = true;
        return this;
    }

    public TransformPlan compile() {
        return RewriteCompiler.compile(this);
    }

    public Namespaces namespaces() {
        return ns;
    }

    public List<Rule> rules() {
        return List.copyOf(rules);
    }

    public boolean droppingComments() {
        return dropComments;
    }

    public boolean droppingProcessingInstructions() {
        return dropPIs;
    }
}
