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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.Source;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * W3C XML Schema test suite (XSTS 2007-06-20, xmlschema2006-11-06; fetched by tools/fetch-xsd-suite.sh, pinned
 * SHA-256) with explicit supported-profile classification. Skipped when the suite is absent.
 *
 * <p>Native profile: a schema test is IN_PROFILE when the native compiler accepts it (all listed documents loaded), or
 * rejects it with SCHEMA_INVALID; OUT_OF_PROFILE when it refuses (unsupported, global constraint, nondeterministic,
 * limit, denied, DOCTYPE). Failures: native accepts a schema the suite marks invalid; native rejects a valid
 * schema as invalid where the JDK reference accepts it; an in-profile instance verdict differs from the suite and
 * from the JDK reference. Disagreements between the suite and the JDK reference are classified (oracle differences),
 * never hidden. Provider bridge: the bridge route verdict equals the direct provider route on every instance.
 */
class W3cXsdSuiteTest {
    static final Path ROOT = Path.of("../testdata/external/xsts/xmlschema2006-11-06");
    static final String TS = "http://www.w3.org/XML/2004/xml-schema-test-suite/";
    static final String XLINK = "http://www.w3.org/1999/xlink";
    static final XmlEngine ENGINE = XmlEngine.secure();

    final Map<String, Long> classes = new TreeMap<>();
    final List<String> failures = new ArrayList<>();
    final List<String> rows = new ArrayList<>();
    /** Instances stopped by the engine's secure default limits (XmlLimits), listed explicitly (OD-V06), never hidden. */
    final List<String> engineLimits = new ArrayList<>();

    static boolean engineLimit(ValidationReport r) {
        return r.status() == ValidationReport.Status.FAILED && r.failure() != null
                && r.failure().code().category() == io.github.xmlith.XmlErrorCategory.LIMIT_EXCEEDED;
    }

    void count(String set, String cls) {
        classes.merge(cls, 1L, Long::sum);
        classes.merge(set + " " + cls, 1L, Long::sum);
    }

    static List<Element> children(Element e, String local) {
        List<Element> r = new ArrayList<>();
        NodeList nl = e.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            if (nl.item(i) instanceof Element c && TS.equals(c.getNamespaceURI()) && c.getLocalName().equals(local)) {
                r.add(c);
            }
        }
        return r;
    }

    static String expected(Element test) {
        List<Element> ex = children(test, "expected");
        return ex.isEmpty() ? "" : ex.get(0).getAttribute("validity");
    }

    static boolean accepted(Element test) {
        List<Element> cur = children(test, "current");
        return cur.isEmpty() || "accepted".equals(cur.get(0).getAttribute("status"));
    }

    static Element parse(Path p) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return f.newDocumentBuilder().parse(p.toFile()).getDocumentElement();
    }

    static SchemaFactory oracleFactory() throws Exception {
        SchemaFactory f = SchemaFactory.newDefaultInstance();
        Oracle.semantic(f); // OD-V02: expansion limit is not a validity rule
        f.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file");   // local suite files only, never the network
        f.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "file");
        f.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
            @Override
            public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
                throw e;
            }
        });
        return f;
    }

    static Boolean jdkInstance(Schema s, Path doc) {
        try {
            Validator v = s.newValidator();
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file");
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "file");
            v.validate(new StreamSource(doc.toFile()));
            return true;
        } catch (org.xml.sax.SAXException e) {
            return false;
        } catch (Exception e) {
            return null;
        }
    }

    @Test
    void suite() throws Exception {
        Assumptions.assumeTrue(Files.isDirectory(ROOT), "XSTS not fetched (tools/fetch-xsd-suite.sh)");
        SchemaResolver resolver = SchemaResolver.offline().approvedRoot(ROOT).allowCycles(true).build();
        SchemaLimits limits = SchemaLimits.defaults();
        Element suite = parse(ROOT.resolve("suite.xml"));
        long groups = 0;
        for (Element ref : children(suite, "testSetRef")) {
            Path setFile = ROOT.resolve(ref.getAttributeNS(XLINK, "href")).normalize();
            Element set = parse(setFile);
            String setName = set.getAttribute("contributor") + "/" + set.getAttribute("name");
            Path base = setFile.getParent();
            for (Element g : children(set, "testGroup")) {
                groups++;
                group(setName, base, g, resolver, limits);
            }
        }
        Path out = Path.of("target/w3c-xsd");
        Files.createDirectories(out);
        StringBuilder md = new StringBuilder("# W3C XSD test suite (XSTS 2007-06-20) — native profile and provider bridge\n\n");
        md.append("Test groups: ").append(groups).append("\n\n| class | count |\n|---|---:|\n");
        classes.forEach((k, v) -> {
            if (!k.contains("/")) {
                md.append("| ").append(k).append(" | ").append(v).append(" |\n");
            }
        });
        md.append("\n## Per test set\n\n| set class | count |\n|---|---:|\n");
        classes.forEach((k, v) -> {
            if (k.contains("/")) {
                md.append("| ").append(k).append(" | ").append(v).append(" |\n");
            }
        });
        md.append("\n## Engine secure-limit cases (OD-V06)\n\n").append(engineLimits.isEmpty() ? "none\n" : String.join("\n", engineLimits) + "\n");
        md.append("\n## Failures\n\n").append(failures.isEmpty() ? "none\n" : String.join("\n", failures)).append('\n');
        Files.writeString(out.resolve("summary.md"), md.toString());
        Files.writeString(out.resolve("cases.csv"), "set,group,test,kind,class,expected,native,jdk\n" + String.join("\n", rows) + "\n");
        System.out.println(md);
        assertTrue(groups > 1000, "suite enumerated");
        assertEquals(List.of(), failures);
    }

    void group(String set, Path base, Element g, SchemaResolver resolver, SchemaLimits limits) throws Exception {
        String gname = g.getAttribute("name");
        List<Element> st = children(g, "schemaTest");
        if (st.isEmpty()) {
            count(set, "NOT_APPLICABLE_NO_SCHEMA_TEST");
            return;
        }
        Element schemaTest = st.get(0);
        if (!accepted(schemaTest)) {
            count(set, "EXCLUDED_NOT_ACCEPTED");
            return;
        }
        List<Path> docs = new ArrayList<>();
        for (Element d : children(schemaTest, "schemaDocument")) {
            docs.add(base.resolve(d.getAttributeNS(XLINK, "href")).normalize());
        }
        String exp = expected(schemaTest);
        // JDK reference
        Schema ref = null;
        try {
            Source[] srcs = new Source[docs.size()];
            for (int i = 0; i < docs.size(); i++) {
                srcs[i] = new StreamSource(docs.get(i).toFile());
            }
            ref = oracleFactory().newSchema(srcs);
        } catch (Exception e) {
            ref = null;
        }
        String jdkSchema = ref != null ? "valid" : "invalid";
        // native
        RecordSchema nat = null;
        String natClass;
        try {
            nat = RecordSchema.compile(SchemaSource.path(docs.get(0)), resolver, limits);
            natClass = nat.schemaDocuments().size() >= docs.size() ? "ACCEPTED" : "ACCEPTED_PARTIAL_SET";
        } catch (SchemaException e) {
            var cat = e.code().category();
            natClass = e.code() == XmlErrorCode.SCHEMA_INVALID || cat == io.github.xmlith.XmlErrorCategory.MALFORMED_XML
                    || cat == io.github.xmlith.XmlErrorCategory.INVALID_ENCODING || cat == io.github.xmlith.XmlErrorCategory.NAMESPACE_ERROR
                    ? "INVALID" : "REFUSED_" + e.code().name();
        }
        if (docs.size() > 1 && !natClass.equals("ACCEPTED")) {
            count(set, "SCHEMA_MULTIDOC_NOT_CLAIMED");
            rows.add(set + "," + gname + ",schema,schema,SCHEMA_MULTIDOC_NOT_CLAIMED," + exp + "," + natClass + "," + jdkSchema);
            return;
        }
        String cls;
        if (natClass.startsWith("ACCEPTED")) {
            if (natClass.equals("ACCEPTED_PARTIAL_SET")) {
                cls = "SCHEMA_MULTIDOC_NOT_CLAIMED";
                nat = null;
            } else if (exp.equals("invalid")) {
                cls = ref == null ? "FAIL_ACCEPTED_INVALID_SCHEMA" : "ORACLE_DIFF_SCHEMA_SUITE_INVALID_JDK_VALID";
                if (ref == null) {
                    failures.add("- " + set + " " + gname + ": native accepted a schema the suite and the JDK reject");
                } else {
                    nat = null; // the reference accepts it; instance comparison below still runs against the JDK
                }
            } else {
                cls = "IN_PROFILE_SCHEMA_VALID";
            }
        } else if (natClass.equals("INVALID")) {
            if (exp.equals("invalid")) {
                cls = "IN_PROFILE_SCHEMA_INVALID";
            } else if (ref == null) {
                cls = "ORACLE_DIFF_SCHEMA_SUITE_VALID_JDK_INVALID";
            } else {
                cls = "FAIL_REJECTED_VALID_SCHEMA";
                failures.add("- " + set + " " + gname + ": native rejected as invalid a schema the suite and the JDK accept");
            }
        } else {
            cls = "OUT_OF_PROFILE_" + natClass.substring("REFUSED_".length());
        }
        count(set, cls);
        rows.add(set + "," + gname + ",schema,schema," + cls + "," + exp + "," + natClass + "," + jdkSchema);
        // provider bridge vs direct provider route (all groups whose schema the provider compiles)
        DocumentValidator dv = null;
        if (docs.size() == 1) {
            try {
                dv = DocumentValidator.compile(SchemaSource.path(docs.get(0)), resolver, ProviderSelection.jdk(), limits);
            } catch (SchemaException e) {
                dv = null;
            }
        }
        for (Element it : children(g, "instanceTest")) {
            if (!accepted(it)) {
                count(set, "EXCLUDED_INSTANCE_NOT_ACCEPTED");
                continue;
            }
            Path doc = base.resolve(children(it, "instanceDocument").get(0).getAttributeNS(XLINK, "href")).normalize();
            String iexp = expected(it);
            Boolean jdk = ref == null ? null : jdkInstance(ref, doc);
            if (dv != null) {
                ValidationReport b = dv.validate(ENGINE, XmlSource.path(doc), ValidationOptions.failFast());
                ValidationReport d = dv.validateWithProvider(XmlSource.path(doc), ValidationOptions.failFast());
                boolean bDoctype = b.failure() != null && b.failure().code() == XmlErrorCode.DOCTYPE_PROHIBITED;
                boolean dDoctype = d.failure() != null && d.failure().code() == XmlErrorCode.DOCTYPE_PROHIBITED;
                if (bDoctype || dDoctype) {
                    count(set, "BRIDGE_INSTANCE_DOCTYPE_REJECTED");
                } else if (engineLimit(b) && !engineLimit(d)) {
                    count(set, "BRIDGE_ENGINE_SECURE_LIMIT");
                    engineLimits.add("- " + set + " " + gname + " " + it.getAttribute("name") + ": bridge " + b.failure().code()
                            + " (engine secure default), direct " + d.status());
                } else if (b.isValid() != d.isValid() || (b.status() == ValidationReport.Status.FAILED) != (d.status() == ValidationReport.Status.FAILED)) {
                    count(set, "FAIL_BRIDGE_DIFFERS_FROM_DIRECT");
                    failures.add("- " + set + " " + gname + " " + it.getAttribute("name") + ": bridge " + b.status() + " vs direct " + d.status());
                } else {
                    count(set, "BRIDGE_EQUALS_DIRECT");
                }
            }
            if (nat == null) {
                continue;
            }
            ValidationReport r = nat.validate(ENGINE, XmlSource.path(doc), RecordSelection.document(), ValidationOptions.collect(100));
            String nv;
            if (r.status() == ValidationReport.Status.FAILED) {
                nv = r.failure().code() == XmlErrorCode.DOCTYPE_PROHIBITED ? "DOCTYPE" : "FAILED_" + r.failure().code();
            } else if (r.isValid()) {
                nv = "valid";
            } else if (r.errors().stream().anyMatch(e -> !e.code().isRefusal())) {
                nv = "invalid";
            } else {
                nv = "refused";
            }
            String ic;
            if (nv.equals("DOCTYPE")) {
                ic = "INSTANCE_DOCTYPE_REJECTED";
            } else if (nv.equals("refused")) {
                ic = "INSTANCE_OUT_OF_PROFILE_REFUSED";
            } else if (nv.startsWith("FAILED") && engineLimit(r)) {
                ic = "INSTANCE_ENGINE_SECURE_LIMIT";
                engineLimits.add("- " + set + " " + gname + " " + it.getAttribute("name") + ": native " + nv + " (engine secure default), JDK " + jdk);
            } else if (nv.startsWith("FAILED")) {
                ic = jdk == null || !jdk ? "INSTANCE_NOT_WELL_FORMED_OR_LIMIT" : "FAIL_INSTANCE_FAILED";
                if (ic.startsWith("FAIL")) {
                    failures.add("- " + set + " " + gname + " " + it.getAttribute("name") + ": native " + nv + ", JDK valid");
                }
            } else if (nv.equals(iexp)) {
                ic = "IN_PROFILE_INSTANCE_PASS";
            } else if (jdk != null && nv.equals(jdk ? "valid" : "invalid")) {
                ic = "ORACLE_DIFF_INSTANCE_SUITE_" + iexp.toUpperCase() + "_JDK_AGREES_WITH_NATIVE";
            } else {
                ic = "FAIL_INSTANCE_" + (nv.equals("valid") ? "ACCEPTED_INVALID" : "REJECTED_VALID");
                failures.add("- " + set + " " + gname + " " + it.getAttribute("name") + ": native " + nv + ", suite " + iexp + ", JDK " + jdk);
            }
            count(set, ic);
            rows.add(set + "," + gname + "," + it.getAttribute("name") + ",instance," + ic + "," + iexp + "," + nv + "," + jdk);
        }
    }
}
