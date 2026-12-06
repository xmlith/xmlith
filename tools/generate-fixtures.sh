#!/usr/bin/env bash
# Regenerates the frozen corpus into testdata/generated/<version> and checks it against the
# committed manifest (never rewrites the manifest; use --write-manifest only for a new corpus version).
set -euo pipefail
cd "$(dirname "$0")/.."
[ -f xmlith-testkit/target/classes/io/github/xmlith/testkit/CorpusTool.class ] || ./mvnw -B -q -pl xmlith-testkit -am install -DskipTests
java -cp xmlith-testkit/target/classes io.github.xmlith.testkit.CorpusTool generate "$@"
