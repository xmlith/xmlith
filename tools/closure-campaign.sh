#!/usr/bin/env bash
# Consolidated verification campaign (run once per release candidate). Every step runs even if an earlier one
# fails; steps.txt records each command's exit code; long output goes to per-step logs.
#   tools/closure-campaign.sh <outdir> [baseline-ref-for-api-report|-] [fuzzSeconds]   ("-" or empty: no API report,
#   e.g. before the first release)
#   STEPS="gates jpms-check" tools/closure-campaign.sh <outdir>      # rerun only the named steps (same output dir)
# Needs: Docker running (JDBC matrix, pyarrow readback, Linux verify), JDK 25 at $JDK25 (default /opt/homebrew/opt/openjdk),
# the W3C/XSTS suites in testdata/external (copied into the fresh clone; fetch with tools/fetch-*-suite.sh).
set -uo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out=${1:?output directory}; mkdir -p "$out"; out=$(cd "$out" && pwd)
base=${2:--}
fuzz=${3:-600}
JDK25=${JDK25:-/opt/homebrew/opt/openjdk}
head=$(git -C "$root" rev-parse --short HEAD)
steps=$out/steps.txt
echo "# closure campaign at $head ($(date -u +%Y-%m-%dT%H:%MZ)); dirty: $(git -C "$root" status --porcelain | wc -l | tr -d ' ') files" > "$steps"
step() { # name, then the command
  local name=$1; shift
  if [ -n "${STEPS:-}" ] && [[ " $STEPS " != *" $name "* ]]; then return; fi
  local t0; t0=$(date +%s)
  ( "$@" ) > "$out/$name.log" 2>&1
  local rc=$?
  echo "$name exit=$rc seconds=$(( $(date +%s) - t0 ))" | tee -a "$steps"
}
tests() { grep -E "Tests run:.*Skipped: [0-9]+$" "$1" | awk -F'[:,]' '{r+=$2; f+=$4; e+=$6; s+=$8} END {print r" tests, "f" failures, "e" errors, "s" skipped"}'; }

clone=$(mktemp -d)/xmlith
git clone -q "$root" "$clone"
mkdir -p "$clone/testdata"
# the W3C XML suite and XSTS are required (fail closed: a missing suite would make the conformance tests skip silently)
for d in testdata/external/xmlconf testdata/external/xsts; do
  [ -d "$root/$d" ] || { echo "missing $d (tools/fetch-w3c-suite.sh, tools/fetch-xsd-suite.sh)" | tee -a "$steps"; exit 1; }
done
cp -R "$root/testdata/external" "$clone/testdata/"
# local-only GPL comparator (gitignored, never distributed, outside the reactor): packaged and checked when present
[ -d "$root/xmlith-benchmarks-vtd" ] && rsync -a --exclude target "$root/xmlith-benchmarks-vtd" "$clone/"
"$root/tools/host-info.sh" > "$out/host-info.txt" 2>&1 || true

step fresh-verify-jdk21 bash -c "cd '$clone' && ./mvnw -B -fae install -DskipTests -q && ./mvnw -B -fae verify -Dxmlith.pyarrow=required -Dxmlith.docker=required"
step fresh-verify-jdk25 bash -c "cd '$clone' && JAVA_HOME='$JDK25' ./mvnw -B -fae verify -Dxmlith.pyarrow=required -Dxmlith.docker=required"
step jdbc-matrix-jdk21 bash -c "cd '$clone' && ./mvnw -B -o test -pl xmlith-jdbc -Dsurefire.excludedGroups=slow,fuzz,benchmark-smoke -Dxmlith.docker=required -Dxmlith.jdbc.sqlserver.emulated=true"
step fuzz-typed-and-recovery bash -c "cd '$clone' && ./mvnw -B -o test -pl xmlith-pipeline -Dtest='TypedPropertyTest,PipelineFuzzTest' -Dxmlith.fuzzSeconds=$fuzz; rc=\$?; mkdir -p '$out/fuzz'; cp xmlith-pipeline/target/fuzz/*.txt '$out/fuzz/'; exit \$rc"
step gates bash -c "cd '$clone' && ./mvnw -B -o -q install -DskipTests; [ ! -f xmlith-benchmarks-vtd/pom.xml ] || ./mvnw -B -o -q -f xmlith-benchmarks-vtd/pom.xml package -DskipTests; tools/check-no-hadoop.sh && cp target/no-hadoop/classpath-jars.txt '$out/no-hadoop-archives.txt' && tools/test-no-hadoop-gate.sh && tools/sbom.sh && cp target/sbom/summary.txt '$out/sbom-summary.txt'"
step dependency-isolation bash -c "cd '$clone' && tools/dependency-isolation.sh"
if [ "$base" != - ]; then
  step api-compat bash -c "cd '$clone' && ./mvnw -B -o -q package -DskipTests && tools/api-compat.sh '$base' '$out/api-compat'"
else
  echo "api-compat skipped (no baseline release)" | tee -a "$steps"
fi
step jpms-check bash -c "cd '$clone' && tools/jpms-check.sh '$out/jpms-check'"
step linux-verify bash -c "cd '$clone' && RESEED=1 tools/linux-verify.sh '$out/linux' 21 25"

{
  echo
  echo "fresh-verify-jdk21: $(tests "$out/fresh-verify-jdk21.log")"
  echo "fresh-verify-jdk25: $(tests "$out/fresh-verify-jdk25.log")"
  echo "jdbc-matrix-jdk21: $(tests "$out/jdbc-matrix-jdk21.log")"
  grep -hE "W3C|APPLICABLE|XSTS" "$out/fresh-verify-jdk21.log" | head -5
} >> "$steps"
cp "$clone"/xmlith-conformance/target/conformance/w3c-results.md "$out/w3c-results.md" || echo "MISSING w3c-results.md" >> "$steps"
cp "$clone"/xmlith-validate/target/w3c-xsd/summary.md "$out/xsts-summary.md" || echo "MISSING xsts summary" >> "$steps"
rm -rf "$(dirname "$clone")"
cat "$steps"
