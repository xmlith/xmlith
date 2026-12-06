#!/usr/bin/env bash
# Runs a qualification command with host evidence (docs/performance/qualification.md): host-info start snapshot,
# host-monitor samples while the command runs (its whole process tree excluded), end snapshot. For protocols whose report
# tools have no formal path of their own (P4–P9); P1/P2/P3/P10 tools collect and judge their host evidence themselves.
#   tools/with-host-evidence.sh <evidence-prefix> <command> [args...]
# Writes <prefix>-host-start.txt, <prefix>-host-during.txt, <prefix>-host-end.txt and <prefix>-command.txt; exits with
# the command's status. Env: HOST_SAMPLE_SECONDS (default 15).
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
p=${1:?evidence prefix}; shift
mkdir -p "$(dirname "$p")"
for f in "$p-command.txt" "$p-host-start.txt" "$p-host-during.txt" "$p-host-end.txt"; do
  # an earlier attempt's host evidence, including a failed or interrupted one, is never overwritten
  [ -e "$f" ] && { echo "refusing to overwrite $f (move the earlier attempt aside, runbook §7)" >&2; exit 2; }
done
printf '%q ' "$@" > "$p-command.txt"; echo >> "$p-command.txt"
"$here/host-info.sh" --phase start > "$p-host-start.txt"
"$@" & b=$!
"$here/host-monitor.sh" "$p-host-during.txt" "$b" "${HOST_SAMPLE_SECONDS:-15}" & m=$!
wait "$b"; rc=$?
wait "$m"
"$here/host-info.sh" --phase end > "$p-host-end.txt"
exit $rc
