# Roadmap

This roadmap states intent, not commitments. Priorities are adjusted based on user feedback.

## 0.9.0 — public preview
- Open-source import, Apache-2.0 licensing, documentation site and CI.
- Maven Central publication under `io.github.xmlith` (namespace verified).
- Released without formal performance qualification: published figures are screening results from a development
  workstation.

## Towards 1.0
- Formal performance qualification (protocols P1–P10) on dedicated bare-metal Linux x86-64 hardware; results published as
  an update to the benchmark report.
- API stabilization based on preview feedback; every incompatible change listed in the changelog.
- Windows verification of the build and test suite on a Windows host.
- Decide whether the Parquet adapter leaves experimental status, based on verified readback coverage and user demand.
- Continued conformance work against the W3C test suites, with out-of-profile cases documented.

## Not planned
- Apache Hadoop support in any form.
- Mandatory native code or a mandatory runtime framework.
