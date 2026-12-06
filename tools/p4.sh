#!/usr/bin/env bash
# P4 validation measurement (protocol P4-v1, docs/performance/methodology.md).
#   tools/p4.sh <label> [runs=1] [quick|frozen]
# 1. P4 equivalence preflight (verdicts, error sites, binding digests) -> bench-results/<label>-preflight; a mismatch
#    stops before any timing.
# 2. <runs> runs of B04Validate + B04ValidateBind via tools/benchmark.sh (provenance, write-once results), row order
#    rotated per run; then B04SchemaCompile once.
# 3. P4Report over all runs (fail-closed completeness; SCREENING labels on non-qualifying hosts).
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; runs="${2:-1}"; mode="${3:-frozen}"
pre="bench-results/${label}-preflight"
if [ -e "$pre" ] || [ -e "bench-results/${label}-summary.md" ]; then
  echo "refusing to overwrite existing results for $label (historical evidence is immutable)" >&2; exit 2
fi
if [ -n "$(git status --porcelain -- . ':(exclude)bench-results')" ] && [ "${ALLOW_DIRTY:-0}" != "1" ]; then
  echo "working tree is dirty; commit first (results from a dirty tree cannot qualify)" >&2; exit 2
fi
./mvnw -B -q -o install -DskipTests 2>/dev/null || ./mvnw -B -q install -DskipTests
jar=xmlith-benchmarks/target/benchmarks.jar
tmp_pre=$(mktemp -d)
java -cp "$jar" io.github.xmlith.bench.P4Preflight "$tmp_pre" > "$tmp_pre/preflight.log" 2>&1 || {
  echo "P4 PREFLIGHT FAILED (see $tmp_pre); no timing run" >&2; exit 1; }
vrows=(NATIVE BRIDGE PROVIDER_DIRECT JDK_STREAM)
brows=(BIND_ONLY VALIDATE_THEN_BIND FUSED JAXB_VALIDATING)
dirs=()
for ((r=0; r<runs; r++)); do
  rv=(); for ((k=0; k<4; k++)); do rv+=("${vrows[$(( (k + r) % 4 ))]}"); done
  rb=(); for ((k=0; k<4; k++)); do rb+=("${brows[$(( (k + r) % 4 ))]}"); done
  PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-r$((r+1))-validate" 'B04Validate\.validate' "$mode" -p validator="$(IFS=,; echo "${rv[*]}")" || true
  PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-r$((r+1))-bind" 'B04ValidateBind\.read' "$mode" -p binder="$(IFS=,; echo "${rb[*]}")" || true
  dirs+=("bench-results/$label-r$((r+1))-validate" "bench-results/$label-r$((r+1))-bind")
done
PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-compile" 'B04SchemaCompile\.run' frozen || true
dirs+=("bench-results/$label-compile")
mkdir -p "$pre"; cp "$tmp_pre"/* "$pre"/; rm -rf "$tmp_pre"
java -cp "$jar" io.github.xmlith.bench.P4Report "$pre" "bench-results/$label-summary.md" "${dirs[@]}"
