#!/usr/bin/env bash
# Samples host suitability while a benchmark runs: appends `tools/host-info.sh --phase during`
# snapshots, separated by "---", every <interval> seconds until <pid> exits. The benchmark's own process tree
# (<pid> and its JMH forks) is excluded from the interference measurement.
#   tools/host-monitor.sh <out-file> <benchmark-pid> [interval-seconds=15]
# Env: XMLITH_EXTRA_PIDS  further process-tree roots that belong to the benchmark (P10: the private PostgreSQL
#      container's main process on Linux), excluded from the interference measurement like <benchmark-pid>.
set -uo pipefail
out="$1"; pid="$2"; iv="${3:-15}"
here="$(cd "$(dirname "$0")" && pwd)"
sleep 2
while kill -0 "$pid" 2>/dev/null; do
  XMLITH_BENCH_PID="$pid ${XMLITH_EXTRA_PIDS:-}" "$here/host-info.sh" --phase during >> "$out"
  echo --- >> "$out"
  for ((i = 0; i < iv; i++)); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
done
