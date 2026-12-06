#!/usr/bin/env bash
# Final formal-qualification scorecard (docs/performance/qualification.md). It COLLECTS: for every protocol it
# finds the report written under the runbook's fixed labels, copies its verdict line(s) and the host-evidence class, and
# marks a missing report INCOMPLETE. It never re-judges a gate: verdicts come from each protocol's own tool (P1 ConfirmTool,
# P2 P2Report, P3 P3Report, P4 P4Report, P5/P6 P56Report, P10 P10Qualification) or, where no tool judges (P7, P8, P9),
# are marked MANUAL with the protocol criteria to apply.
#   tools/qualification-scorecard.sh [root=bench-results] > <root>/q-scorecard.md
set -uo pipefail
cd "$(dirname "$0")/.."
. tools/candidate.env
root=${1:-bench-results}
jar=xmlith-benchmarks/target/benchmarks.jar
missing=0
cell() { tr '\n' ' ' | sed -e 's/|/\\|/g' -e 's/  */ /g' -e 's/ $//'; }
host() { # <prefix>: host class of a run wrapped by tools/with-host-evidence.sh (<prefix>-host-*.txt), or <dir>/ for a
  # tool that writes its own <dir>/host-*.txt (tools/benchmark.sh)
  local s=$1-host-start.txt d=$1-host-during.txt e=$1-host-end.txt
  case "$1" in */) s=$1host-start.txt; d=$1host-during.txt; e=$1host-end.txt ;; esac
  if [ -f "$s" ] && [ -f "$d" ] && [ -f "$e" ]; then
    java -cp "$jar" io.github.xmlith.bench.HostEvidence "$s" "$d" "$e" 2>&1 | cell
  else
    echo "INCOMPLETE (host evidence missing: ${s%start.txt}*.txt)"
  fi
}
row() { # <protocol> <report> <grep -E pattern> <host class> [MANUAL criteria]
  local p=$1 f=$2 pat=$3 h=$4 manual=${5:-}
  if [ ! -s "$f" ]; then
    printf '| %s | `%s` | **INCOMPLETE** (report missing) | %s |\n' "$p" "$f" "$h"; missing=1; return
  fi
  local v; v=$(grep -m4 -E "$pat" "$f" | cell)
  [ -n "$manual" ] && v="MANUAL — $manual. Collected: ${v:-(no matching line)}"
  printf '| %s | `%s` | %s | %s |\n' "$p" "$f" "${v:-**INCOMPLETE** (no verdict line found)}" "$h"
}
echo "# Formal qualification scorecard (collected, not re-judged)"
echo
echo "Generated $(date -u +%Y-%m-%dT%H:%M:%SZ) from \`$root\`. Production candidate \`${CANDIDATE:-manifest $CANDIDATE_MANIFEST}\`; measured checkout"
echo "\`$(git rev-parse HEAD 2>/dev/null || echo unknown)\`; benchmarks jar SHA-256 \`$( (sha256sum "$jar" 2>/dev/null || shasum -a 256 "$jar") | cut -c1-64)\`."
echo
echo "| Protocol | Report | Verdict line(s) from the protocol's own tool | Host evidence class |"
echo "|---|---|---|---|"
row P1 "$root/q-p1-summary.md" 'Verdict|PASS|CONFIRMED|INCOMPLETE' "decided by ConfirmTool"
row P2 "$root/q-p2-summary.md" '^Verdict' "decided by P2Report"
row P3 "$root/q-p3/p3-verdict.txt" '.' "decided by P3Report"
row P4 "$root/q-p4-summary.md" '→|P4 .*(MET|INCOMPLETE)' "$(host "$root/q-p4")"
row "P4 macro (informational)" "$root/q-p4-macro/p4macro.csv" '.' "$(host "$root/q-p4-macro")" "informational rows, no gate"
for i in 1 2 3; do row "P5 run $i" "$root/q-p5-$i-summary.md" '→ \*\*P5|INCOMPLETE' "$(host "$root/q-p5-$i")"; done
row P6 "$root/q-p6-summary.md" '→ \*\*P6|INCOMPLETE' "$(host "$root/q-p6")"
row "P7 run 1" "$root/q-p7/run1.txt" '.' "$(host "$root/q-p7/run1")" "P789-v1 P7 criteria (runbook §4)"
row "P7 run 2" "$root/q-p7/run2.txt" '.' "$(host "$root/q-p7/run2")" "P789-v1 P7 criteria (runbook §4)"
row "P8 W1" "$root/q-p8-w1.txt" 'median' "$(host "$root/q-p8-w1")" "P789-v1 P8 (median of 5, digests equal)"
row "P8 W2" "$root/q-p8-w2.txt" 'median' "$(host "$root/q-p8-w2")" "P789-v1 P8 (median of 5, digests equal)"
row P9 "$root/q-p9/report.md" 'B09' "$(host "$root/q-p9/")" "P789-v1 P9: NATIVE_ASYNC / AALTO_ASYNC >= 1.00 (median) in each of the 4 cells, no leak"
row P10 "$root/q-p10/p10-qualification.txt" '^(Measurement class|Verdict):' "decided by P10Qualification"
echo
if [ $missing = 0 ]; then
  echo "All reports present. Formal qualification is complete only if every row's host evidence class is FORMAL (or decided"
  echo "FORMAL by its tool) and every MANUAL row has been evaluated against its protocol; a NOT MET or FAIL row stays failed"
  echo "and goes to the maintainer for a release decision."
else
  echo "**INCOMPLETE:** at least one report is missing; formal qualification is not complete."
fi
