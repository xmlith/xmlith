#!/usr/bin/env bash
# Aggregated Javadoc of the published modules (internal modules skipped) into <outdir>.
# Prerequisite: ./mvnw -B install -DskipTests.   Usage: tools/docs/javadoc.sh <outdir>
set -euo pipefail
cd "$(dirname "$0")/../.."
out=${1:?outdir}
./mvnw -B -ntp -q org.apache.maven.plugins:maven-javadoc-plugin:3.12.0:aggregate \
  -DskippedModules=xmlith-testkit,xmlith-binding-tests,xmlith-conformance,xmlith-benchmarks,xmlith-examples,xmlith-simd \
  -Ddoclint=none -Dnotimestamp=true -Dquiet=true -DdocTitle="Xmlith API" -DwindowTitle="Xmlith API"
rm -rf "$out"; mkdir -p "$(dirname "$out")"
cp -R target/reports/apidocs "$out"
echo "javadoc: $(find "$out" -name '*.html' | wc -l | tr -d ' ') pages in $out"
