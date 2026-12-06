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
package io.github.xmlith.transform.internal;

import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.XmlChars;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.QueryOptions;
import io.github.xmlith.query.internal.Compiler;
import io.github.xmlith.query.internal.PathSpec;
import io.github.xmlith.query.internal.Program;
import io.github.xmlith.transform.RewriteTransform;
import io.github.xmlith.transform.TransformPlan;

/** Compiles a {@link RewriteTransform}. */
public final class RewriteCompiler {
    /** A compiled rule. */
    public static final class Rule {
        public final String kind;
        public final PathSpec path;
        public final String attrUri;
        public final String attrLocal;
        public final String newUri;
        public final String newLocal;
        public final String newPrefix;
        public final Program predicate;
        public final String text;

        Rule(String kind, PathSpec path, String[] attr, String[] name, Program predicate, String text) {
            this.kind = kind;
            this.path = path;
            this.attrUri = attr == null ? null : attr[0];
            this.attrLocal = attr == null ? null : attr[1];
            this.newUri = name == null ? null : name[0];
            this.newLocal = name == null ? null : name[1];
            this.newPrefix = name == null ? null : name[2];
            this.predicate = predicate;
            this.text = text;
        }
    }

    private RewriteCompiler() {
    }

    static XmlException invalid(String m) {
        return new XmlException(XmlErrorCode.TRANSFORM_INVALID, m, XmlLocation.UNKNOWN);
    }

    public static TransformPlan compile(RewriteTransform t) {
        List<Rule> out = new ArrayList<>();
        QueryOptions qo = QueryOptions.defaults();
        for (var e : t.namespaces().bindings().entrySet()) {
            RecordCompiler.str("namespace prefix", e.getKey(), 65_536);
            RecordCompiler.str("namespace URI", e.getValue(), 65_536);
        }
        for (RewriteTransform.Rule r : t.rules()) {
            int maxExpr = qo.limits().maxExpressionBytes();
            RecordCompiler.str("rewrite path", r.path(), maxExpr);
            RecordCompiler.str("rewrite predicate", r.predicate(), maxExpr);
            RecordCompiler.str("rewrite attribute", r.attribute(), qo.limits().maxLiteralBytes());
            RecordCompiler.str("rewrite name", r.newName(), qo.limits().maxLiteralBytes());
            PathSpec ps = Compiler.query(r.path(), t.namespaces(), qo);
            for (PathSpec.Step s : ps.steps) {
                if (s.predicate != null) {
                    throw invalid("rewrite rule path " + r.path() + ": predicates are not allowed (use filterRecords)");
                }
            }
            if (ps.terminal != PathSpec.TERM_ELEMENT) {
                throw invalid("rewrite rule path " + r.path() + " must select elements");
            }
            if (ps.steps.length > 64) {
                throw new XmlException(XmlErrorCode.TRANSFORM_LIMIT, "rewrite rule path with more than 64 steps", XmlLocation.UNKNOWN);
            }
            Program pred = null;
            if (r.predicate() != null) {
                pred = Compiler.expression(r.predicate(), t.namespaces(), qo);
                if (pred.resultType != Program.T_BOOL) {
                    throw invalid("filterRecords predicate must be boolean: " + r.predicate());
                }
                if (!pred.attributeOnly) {
                    throw new XmlException(XmlErrorCode.TRANSFORM_UNSUPPORTED, "filterRecords(" + r.path() + ", " + r.predicate()
                            + "): a predicate on child values needs record buffering; use a record transform (Transform.records)",
                            XmlLocation.UNKNOWN);
                }
            }
            String[] attr = r.attribute() == null ? null : qname(r.attribute(), t.namespaces(), true);
            String[] name = r.newName() == null ? null : qname(r.newName(), t.namespaces(), r.kind().equals("renameAttribute"));
            out.add(new Rule(r.kind(), ps, attr, name, pred, r.kind() + " " + ps.canonical + (attr == null ? "" : " @" + r.attribute())
                    + (name == null ? "" : " -> " + r.newName()) + (r.predicate() == null ? "" : " [" + pred.canonical + "]")));
        }
        return TransformPlan.rewrite(t, out);
    }

    /** {uri, local, prefix} of a QName through the transform's namespace bindings. */
    static String[] qname(String q, Namespaces ns, boolean attribute) {
        int c = q.indexOf(':');
        String prefix = c < 0 ? "" : q.substring(0, c);
        String local = c < 0 ? q : q.substring(c + 1);
        if (!XmlChars.isNCName(local) || (c >= 0 && !XmlChars.isNCName(prefix))) {
            throw invalid("invalid QName '" + q + "'");
        }
        if (prefix.isEmpty()) {
            return new String[] {"", local, ""};
        }
        String uri = ns.uriFor(prefix);
        if (uri == null) {
            throw invalid("unbound prefix '" + prefix + "' in '" + q + "' (bind it in Namespaces)");
        }
        return new String[] {uri, local, prefix};
    }
}
