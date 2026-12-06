#!/usr/bin/env bash
# Final frozen-protocol run (Baseline + comparison in one run, idle machine).
#   tools/final-run.sh <label>
set -euo pipefail
cd "$(dirname "$0")/.."
label="${1:-m1-final}"
./mvnw -B -ntp -o -q install -DskipTests
tools/benchmark.sh "$label" 'B01RawEvents|B01Strings|B02Bind|B03Project|DigestOverhead' frozen
for fx in C03-100M C06-100M; do
  tools/macro.sh "$label-macro" "$fx" 5 JDK WOODSTOX AALTO NATIVE
done
echo "final run complete: bench-results/$label"
