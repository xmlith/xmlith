#!/usr/bin/env bash
# Confirmation protocol (docs/performance/methodology.md): K independent frozen runs with the engine
# execution order rotated per run, then a cross-run summary. A gate is confirmed only if every run's point
# estimate clears the floor (and each run is individually COMPLETE).
#   tools/confirm.sh <label> <jmh-regex> [runs=3] [p1-floor=0.80]
# The 0.80 default is the historical screening floor, kept so earlier campaigns reproduce. Formal P1
# (XMLITH_QUALIFICATION_HOST=1, docs/performance/qualification.md) is refused before any run unless the
# frozen gate benchmark and the frozen P1 threshold are given explicitly:
#   tools/confirm.sh q-p1 'B01RawEvents.rawEvents' 3 1.05
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; regex="$2"; runs="${3:-3}"; floor="${4:-0.80}"
p1_gate='B01RawEvents.rawEvents'; p1_threshold=1.05   # docs/performance/protocol.md "P1 gate (frozen)"
if [ "${XMLITH_QUALIFICATION_HOST:-0}" = 1 ]; then
  if [ "$#" -lt 4 ] || [ "$4" != "$p1_threshold" ]; then
    echo "refusing formal P1: the floor must be given explicitly as the frozen P1 threshold $p1_threshold (got '${4:-none: default 0.80}')" >&2
    exit 2
  fi
  if [ "$regex" != "$p1_gate" ]; then
    echo "refusing formal P1: the regex must be exactly '$p1_gate' (got '$regex'); informational B01Strings/DigestOverhead run separately (runbook §5)" >&2
    exit 2
  fi
fi
order=(JDK WOODSTOX AALTO NATIVE)
for ((r=0; r<runs; r++)); do
  rot=()
  for ((k=0; k<${#order[@]}; k++)); do rot+=("${order[$(( (k + r) % ${#order[@]} ))]}"); done
  eng=$(IFS=,; echo "${rot[*]}")
  echo "run $((r+1))/$runs engine order: $eng"
  tools/benchmark.sh "$label-r$((r+1))" "$regex" frozen -p engine="$eng"
done
dirs=(); for ((r=1; r<=runs; r++)); do dirs+=("bench-results/$label-r$r"); done
java -cp xmlith-benchmarks/target/benchmarks.jar io.github.xmlith.bench.ConfirmTool "$floor" "bench-results/$label-summary.md" "${dirs[@]}"
