# Third-party notices

Xmlith's own code is licensed under the Apache License, Version 2.0 (see `LICENSE` and `NOTICE`). Xmlith artifacts do not
contain third-party code: no third-party source is copied into this repository and no artifact shades or bundles
third-party classes. Third-party components are separate artifacts that a build tool (for example Maven) obtains from
their publishers, under their own licenses, **only when you add the Xmlith module that needs them**. Their licenses are
not changed by Xmlith. If you redistribute any of them (for example in an application image), follow their licenses and
carry their notices unchanged.

The authoritative list for a given release is the release SBOM (CycloneDX) published with it; versions below are those
of this source tree.

## Core engine — no third-party dependencies

`xmlith-api`, `xmlith-core`, `xmlith-stax`, `xmlith-sax`, `xmlith-binding`, `xmlith-binding-processor`,
`xmlith-schema-codegen`, `xmlith-validate`, `xmlith-validate-binding`, `xmlith-query`, `xmlith-transform`,
`xmlith-pipeline`, `xmlith-jaxp`, `xmlith-jdbc`, `xmlith-simd` and `xmlith-cli` depend only on the JDK and on other
Xmlith modules. `xmlith-jdbc` bundles no JDBC driver: you supply the driver of your database.

## Optional modules and their runtime dependencies

| Xmlith module | Component | Version | License |
|---|---|---|---|
| `xmlith-saxon` | Saxon-HE (`net.sf.saxon:Saxon-HE`) | 12.9 | Mozilla Public License 2.0 |
| `xmlith-saxon` | XML Resolver (`org.xmlresolver:xmlresolver`, including its `data` classifier) | 5.3.3 | Apache License 2.0 |
| `xmlith-jaxb-jakarta` | Jakarta XML Binding API (`jakarta.xml.bind:jakarta.xml.bind-api`) | 4.0.5 | BSD-3-Clause (Eclipse Distribution License 1.0) |
| `xmlith-jaxb-jakarta` | Eclipse Implementation of JAXB (`org.glassfish.jaxb:jaxb-runtime`, `jaxb-core`, `txw2`) | 4.0.9 | BSD-3-Clause (Eclipse Distribution License 1.0) |
| `xmlith-jaxb-jakarta` | istack common utility runtime (`com.sun.istack:istack-commons-runtime`) | 4.1.2 | BSD-3-Clause (Eclipse Distribution License 1.0) |
| `xmlith-jaxb-jakarta` | Jakarta Activation API (`jakarta.activation:jakarta.activation-api`) | 2.1.4 | BSD-3-Clause (Eclipse Distribution License 1.0) |
| `xmlith-jaxb-jakarta` | Eclipse Angus Activation (`org.eclipse.angus:angus-activation`) | 2.0.3 | BSD-3-Clause (Eclipse Distribution License 1.0) |
| `xmlith-arrow` | Apache Arrow Java (`org.apache.arrow:arrow-vector`, `arrow-format`, `arrow-memory-core`, `arrow-memory-unsafe`) | 20.0.0 | Apache License 2.0 |
| `xmlith-arrow` | FlatBuffers Java (`com.google.flatbuffers:flatbuffers-java`) | 25.2.10 | Apache License 2.0 |
| `xmlith-arrow` | Jackson (`jackson-core`, `jackson-databind`, `jackson-annotations`, `jackson-datatype-jsr310`) | 2.23.0 / 2.23 | Apache License 2.0 |
| `xmlith-arrow` | Apache Commons Codec (`commons-codec:commons-codec`) | 1.23.0 | Apache License 2.0 |
| `xmlith-arrow` | SLF4J API (`org.slf4j:slf4j-api`) | 2.0.20 | MIT License |
| `xmlith-parquet` (experimental) | Hardwood (`dev.hardwood:hardwood-core`) | 1.1.0.CR1 | Apache License 2.0 |

Apache Hadoop is not used in any form (no Hadoop artifact, shaded copy or compatibility shim); the Parquet adapter is
Hadoop-free.

## Used only to build, test or benchmark Xmlith (never part of an Xmlith artifact)

| Purpose | Component | License |
|---|---|---|
| Tests | JUnit Jupiter / JUnit Platform 6.1.3 | Eclipse Public License 2.0 |
| Database tests | Testcontainers 2.0.5 | MIT License |
| Database tests (drivers) | PostgreSQL JDBC 42.7.15 (BSD-2-Clause); H2 2.3.232 (MPL-2.0 or EPL-1.0); MariaDB Connector/J 3.5.11 (LGPL-2.1-or-later); Microsoft JDBC Driver for SQL Server 13.6.3 (MIT); Oracle JDBC ojdbc11 23.26.4.0.0 (Oracle Free Use Terms and Conditions); SQLite JDBC 3.54.1.0 (Apache-2.0) | as listed |
| Benchmarks | JMH 1.37 | GPL-2.0 with the Classpath Exception |
| Benchmark comparators | Woodstox 7.3.0 (Apache-2.0); Stax2 API 4.3.2 (BSD-2-Clause); Aalto XML 1.4.0 (Apache-2.0); Jackson XML 2.23.0 (Apache-2.0); Eclipse Implementation of JAXB 4.0.9 (BSD-3-Clause) | as listed |
| Conformance tests | W3C XML Conformance Test Suite 20130923 and W3C XML Schema Test Suite 2007-06-20 — downloaded by `tools/` scripts and verified against the checksums in `testdata/manifests/`; not stored in this repository | W3C licenses of the respective suites |

The benchmark comparison against VTD-XML (GPL-2.0) uses a separate local harness that is not part of this repository or
any Xmlith distribution.
