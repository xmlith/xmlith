#!/usr/bin/env bash
# P5 transformation measurement (protocol P5-v1, docs/performance/methodology.md).
#   tools/p5.sh <label> [quick|frozen]
# 1. P5 equivalence preflight (bytes / canonical events, native counts, negative inputs) -> bench-results/<label>-preflight;
#    a mismatch stops before any timing.
# 2. B05Transform via tools/benchmark.sh (provenance, write-once): bind cells (T1, T2, T4), T5 (no manual row), T3 rewrites.
# 3. P56Report p5 over the runs (fail-closed; SCREENING on non-qualifying hosts).
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; mode="${2:-frozen}"
pre="bench-results/${label}-preflight"
if [ -e "$pre" ] || [ -e "bench-results/${label}-summary.md" ]; then
  echo "refusing to overwrite existing results for $label (historical evidence is immutable)" >&2; exit 2
fi
if [ -n "$(git status --porcelain -- . ':(exclude)bench-results')" ] && [ "${ALLOW_DIRTY:-0}" != "1" ]; then
  echo "working tree is dirty; commit first" >&2; exit 2
fi
./mvnw -B -q -o install -DskipTests 2>/dev/null || ./mvnw -B -q install -DskipTests
jar=xmlith-benchmarks/target/benchmarks.jar
tmp_pre=$(mktemp -d)
java -Xmx4g -cp "$jar" io.github.xmlith.bench.P5Preflight "$tmp_pre" > "$tmp_pre/preflight.log" 2>&1 || {
  echo "P5 PREFLIGHT FAILED (see $tmp_pre); no timing run" >&2; exit 1; }
mkdir -p "$pre"; cp "$tmp_pre"/* "$pre"/; rm -rf "$tmp_pre"
bind_cells="T1/C03-1M,T1/C03-10M,T2/C03-1M,T2/C03-10M,T4/ORD-1M,T4/ORD-10M"
PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-bind" 'B05Transform\.run' "$mode" -p cell="$bind_cells" \
  -p row=NATIVE_FUSED,STAGED_HAND_AALTO,STAGED_HAND_WOODSTOX,STAGED_JACKSON_XML,NATIVE_UNFUSED,MANUAL_STAX_SINGLE_PASS || true
PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-validate" 'B05Transform\.run' "$mode" -p cell=T5/C03-1M,T5/C03-10M \
  -p row=NATIVE_FUSED,STAGED_HAND_AALTO,STAGED_HAND_WOODSTOX,STAGED_JACKSON_XML,NATIVE_UNFUSED || true
PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-rewrite" 'B05Transform\.run' "$mode" -p cell=T3/C03-1M,T3/C03-10M \
  -p row=NATIVE_FUSED,STAGED_DOM,STAGED_XSLT_JDK,MANUAL_STAX_SINGLE_PASS || true
java -cp "$jar" io.github.xmlith.bench.P56Report p5 "bench-results/$label-summary.md" \
  "bench-results/$label-bind" "bench-results/$label-validate" "bench-results/$label-rewrite" > /dev/null
grep -E '^\*\*(Geomean|P5)' "bench-results/$label-summary.md" || true
