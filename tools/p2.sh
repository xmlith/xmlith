#!/usr/bin/env bash
# P2 full-binding measurement and confirmation (protocol P2-v1, docs/performance/methodology.md).
#   tools/p2.sh <label> [runs=3] [quick|frozen]
# 1. P2 equivalence preflight (read digests of all rows, write read-back digests) -> bench-results/<label>-preflight;
#    a mismatch stops before any timing.
# 2. <runs> runs of B05BindRead + B05BindWrite via tools/benchmark.sh (provenance, host snapshots at start / during /
#    end, write-once results), each with the binder order rotated by run (-p binder=...; executed order verified).
# 3. P2Report over all runs: fail-closed completeness, gate per run, campaign / qualification blockers.
# Mac results are SCREENING; P2 PASS requires a dedicated Linux x86-64 host (confirmation.md section 8).
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; runs="${2:-3}"; mode="${3:-frozen}"
pre="bench-results/${label}-preflight"
if [ -e "$pre" ] || [ -e "bench-results/${label}-summary.md" ]; then
  echo "refusing to overwrite existing results for $label (historical evidence is immutable)" >&2; exit 2
fi
if [ -n "$(git status --porcelain -- . ':(exclude)bench-results')" ] && [ "${ALLOW_DIRTY:-0}" != "1" ]; then
  echo "working tree is dirty; commit first (results from a dirty tree cannot qualify)" >&2; exit 2
fi
./mvnw -B -q -o install -DskipTests 2>/dev/null || ./mvnw -B -q install -DskipTests
jar=xmlith-benchmarks/target/benchmarks.jar
# correctness before timing; written outside the tree so the runs still see a clean working tree
tmp_pre=$(mktemp -d)
java -cp "$jar" io.github.xmlith.bench.P2Preflight "$tmp_pre" > "$tmp_pre/preflight.log" 2>&1 || {
  echo "P2 PREFLIGHT FAILED (see $tmp_pre); no timing run" >&2; exit 1; }
order=(NATIVE JAXB_RI JAXB_STAX_WOODSTOX JACKSON_XML HAND_WOODSTOX HAND_AALTO HAND_JDK)
dirs=()
for ((r=0; r<runs; r++)); do
  rot=(); for ((k=0; k<${#order[@]}; k++)); do rot+=("${order[$(( (k + 3 * r) % ${#order[@]} ))]}"); done
  eng=$(IFS=,; echo "${rot[*]}")
  echo "run $((r+1))/$runs binder order: $eng"
  PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-r$((r+1))" 'B05Bind(Read|Write)' "$mode" -p binder="$eng" || true
  dirs+=("bench-results/$label-r$((r+1))")
done
mkdir -p "$pre"; cp "$tmp_pre"/* "$pre"/; rm -rf "$tmp_pre"
java -cp "$jar" io.github.xmlith.bench.P2Report "$pre" "bench-results/$label-summary.md" "${dirs[@]}"
