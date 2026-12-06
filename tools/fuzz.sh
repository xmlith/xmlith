#!/usr/bin/env bash
# Timed fuzz campaign: runs the selected targets (default: all three) in parallel JVMs.
#   tools/fuzz.sh <seconds-per-target> [seed] [targets...]   targets: timedParser timedWriter timedDecoder
set -euo pipefail
cd "$(dirname "$0")/.."
secs="${1:-1800}"; seed="${2:-101}"; shift $(( $# >= 2 ? 2 : $# ))
targets=("$@"); [ ${#targets[@]} -eq 0 ] && targets=(timedParser timedWriter timedDecoder)
./mvnw -B -ntp -o -q -pl xmlith-conformance test-compile
for t in "${targets[@]}"; do
  ./mvnw -B -ntp -o -q -Pfuzz -pl xmlith-conformance surefire:test -Dtest="FuzzTest#$t" -Dxmlith.fuzzSeconds="$secs" \
    -Dxmlith.fuzzSeed="$seed" -Dsurefire.reportsDirectory="target/surefire-fuzz-$t" > "xmlith-conformance/target/fuzz-$t.log" 2>&1 &
done
wait
grep -h "target=" xmlith-conformance/target/fuzz/timed-*.txt
