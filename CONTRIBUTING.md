# Contributing to Xmlith

Thank you for your interest in Xmlith. This guide explains how to build the project, the engineering rules every change
must follow, and how contributions are accepted.

## Ground rules

- Be respectful: participation is governed by the [Code of Conduct](CODE_OF_CONDUCT.md).
- Report security vulnerabilities privately as described in [SECURITY.md](SECURITY.md), never in a public issue.
- For larger changes, open an issue first so the approach can be agreed before you invest time.

## Building

Requirements: JDK 21 or newer (the project is verified on JDK 21 and JDK 25). The Maven Wrapper is included.

```sh
./mvnw -B verify                    # full build and test suite
./mvnw -B install -DskipTests       # install snapshot artifacts into your local Maven repository
tools/license-headers.sh check      # every Java source carries the Apache-2.0 header
tools/check-no-hadoop.sh            # no Apache Hadoop artifact anywhere in the build
```

Benchmarks and the large test corpora are optional: `tools/generate-fixtures.sh` generates the deterministic corpus
(never commit generated data) and `docs/performance/methodology.md` describes how benchmarks are run and reported.

## Engineering rules

- `xmlith-api` and `xmlith-core` depend on the JDK only (enforced by the Maven Enforcer plugin). No regex-based parsing, no
  recursion on input depth, no `sun.misc.Unsafe`, native code, incubator modules or preview features in the engine.
- Apache Hadoop is prohibited in every form (direct, transitive, shaded or relocated); `enforce-no-hadoop` and
  `tools/check-no-hadoop.sh` must pass.
- Optional adapters (`xmlith-arrow`, `xmlith-parquet`, `xmlith-jdbc`, `xmlith-saxon`, `xmlith-jaxb-jakarta`) are never
  depended on by the core modules, and adapter-specific JVM flags are never applied globally.
- Every bug fix comes with a regression test that fails without the fix. Do not weaken assertions, limits or test
  workloads to make a build pass.
- Performance work starts from a reproducible benchmark; benchmark workloads and thresholds are not changed after their
  results are known (a change needs a new protocol version and a recorded decision).
- Architecturally significant changes are recorded as architecture decision records (see `docs/architecture/`).
- New Java files carry the Apache-2.0 header (`tools/license-headers.sh apply`).

## Developer Certificate of Origin (DCO)

Xmlith uses the [Developer Certificate of Origin 1.1](DCO) instead of a contributor license agreement. By signing off a
commit you certify that you have the right to submit it under the project's license. Add a `Signed-off-by` line to every
commit with:

```sh
git commit -s -m "Describe the change"
```

The sign-off must use your real name and an e-mail address you control, and must match the commit author. Pull requests
with commits lacking a valid sign-off cannot be merged. Contributions are accepted under the Apache License, Version 2.0.

## Pull requests

1. Fork the repository and create a topic branch.
2. Keep changes focused; include tests and documentation updates.
3. Run `./mvnw -B verify` on JDK 21 (and JDK 25 if you can) before opening the pull request.
4. Fill in the pull request template, including the DCO and test checklist.

Maintainers review pull requests as described in [GOVERNANCE.md](GOVERNANCE.md).
