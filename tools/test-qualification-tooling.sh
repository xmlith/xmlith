#!/usr/bin/env bash
# Targeted checks of the formal-qualification tooling corrections.
# Runs no benchmark and changes nothing outside a temporary directory:
# detectors and drivers are replaced by PATH stubs or copied into a scratch tree beside stub tools.
#   tools/test-qualification-tooling.sh        -> one PASS/FAIL line per check; exit 1 on any FAIL
set -uo pipefail
cd "$(dirname "$0")/.."
repo=$(pwd)
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
fail=0; n=0
check() { n=$((n + 1)); if [ "$2" = 1 ]; then printf 'PASS  %s\n' "$1"; else printf 'FAIL  %s — %s\n' "$1" "${3:-}"; fail=1; fi; }
is() { [ "$1" = "$2" ] && echo 1; }
stub() { # <dir> <stdout> <exit>: a systemd-detect-virt stub
  mkdir -p "$1"; printf '#!/bin/sh\nprintf "%%b" "%s"\nexit %s\n' "$2" "$3" > "$1/systemd-detect-virt"; chmod +x "$1/systemd-detect-virt"
}

echo "# virtualization status (tools/virt-status.sh; detector from PATH only)"
virt() { env -i PATH="$1" /bin/bash "$repo/tools/virt-status.sh"; }
stub "$tmp/bare" 'none\n' 1;          v=$(virt "$tmp/bare");  check "bare metal: 'none', exit 1 → none" "$(is "$v" none)" "$v"
stub "$tmp/kvm" 'kvm\n' 0;            v=$(virt "$tmp/kvm");   check "virtual machine: 'kvm', exit 0 → kvm" "$(is "$v" kvm)" "$v"
stub "$tmp/docker" 'docker\n' 0;      v=$(virt "$tmp/docker"); check "container: 'docker', exit 0 → docker" "$(is "$v" docker)" "$v"
mkdir -p "$tmp/empty";                v=$(virt "$tmp/empty"); check "detector unavailable → unknown" "$(case $v in unknown*) echo 1;; esac)" "$v"
stub "$tmp/n0" 'none\n' 0;            v=$(virt "$tmp/n0");    check "'none' with exit 0 (undocumented) → unknown" "$(case $v in unknown*) echo 1;; esac)" "$v"
stub "$tmp/e1" '' 1;                  v=$(virt "$tmp/e1");    check "empty output, exit 1 → unknown" "$(case $v in unknown*) echo 1;; esac)" "$v"
stub "$tmp/ml" 'none\nunknown\n' 1;   v=$(virt "$tmp/ml");    check "multi-line output → unknown" "$(case $v in unknown*) echo 1;; esac)" "$v"
stub "$tmp/err" 'Failed to check\n' 2; v=$(virt "$tmp/err"); check "error text, exit 2 → unknown" "$(case $v in unknown*) echo 1;; esac)" "$v"

echo "# the preflight's own bare-metal line"
pre() { PATH="$1:$PATH" tools/qualification-preflight.sh 2>&1 | grep -A1 'bare metal (systemd-detect-virt)'; }
l=$(pre "$tmp/bare"); check "preflight PASS on bare metal (none, exit 1)" "$(printf '%s\n' "$l" | head -1 | grep -qE '^PASS .* none$' && [ "$(printf '%s\n' "$l" | sed -n 2p | grep -c unknown)" = 0 ] && echo 1)" "$l"
l=$(pre "$tmp/kvm");  check "preflight FAIL on a virtual machine (kvm)" "$(printf '%s\n' "$l" | head -1 | grep -qE '^FAIL .* kvm$' && echo 1)" "$l"
if command -v systemd-detect-virt >/dev/null 2>&1; then
  check "preflight FAIL without a detector (host has one; covered above by the helper)" 1
else
  l=$(PATH="$PATH" tools/qualification-preflight.sh 2>&1 | grep 'bare metal (systemd-detect-virt)')
  check "preflight FAIL without a detector" "$(echo "$l" | grep -qE '^FAIL .*unknown \(systemd-detect-virt unavailable\)$' && echo 1)" "$l"
fi
check "host-info.sh takes virtualization from virt-status.sh (no 'none' default)" \
  "$(grep -q 'virt=$("$(dirname "$0")/virt-status.sh")' tools/host-info.sh && ! grep -q '\[ -z "$virt" \] && virt=none' tools/host-info.sh && echo 1)"

echo "# formal P1 guard (tools/confirm.sh in a scratch tree, stub benchmark.sh and java)"
w="$tmp/tree"; mkdir -p "$w/tools" "$w/bin"; cp tools/confirm.sh "$w/tools/"
printf '#!/bin/sh\necho "$*" >> "%s/bench-calls"\n' "$w" > "$w/tools/benchmark.sh"
printf '#!/bin/sh\necho "$*" >> "%s/java-calls"\n' "$w" > "$w/bin/java"; chmod +x "$w/tools/benchmark.sh" "$w/bin/java"
conf() { rm -f "$w/bench-calls" "$w/java-calls"; env PATH="$w/bin:$PATH" XMLITH_QUALIFICATION_HOST="$1" "$w/tools/confirm.sh" "${@:2}" >/dev/null 2>&1; echo $?; }
rc=$(conf 1 q-p1 'B01RawEvents.rawEvents' 3);    check "formal: floor omitted (old runbook) → refused before any run" "$( [ "$rc" = 2 ] && [ ! -e "$w/bench-calls" ] && echo 1)" "exit $rc"
rc=$(conf 1 q-p1 'B01RawEvents.rawEvents' 3 0.80); check "formal: floor 0.80 → refused" "$( [ "$rc" = 2 ] && [ ! -e "$w/bench-calls" ] && echo 1)" "exit $rc"
rc=$(conf 1 q-p1 'B01RawEvents|B01Strings|DigestOverhead' 3 1.05); check "formal: old regex with DigestOverhead → refused" "$( [ "$rc" = 2 ] && [ ! -e "$w/bench-calls" ] && echo 1)" "exit $rc"
rc=$(conf 1 q-p1 'B01RawEvents.rawEvents' 3 1.05)
check "formal: runbook command → 3 rotated frozen gate runs, ConfirmTool at 1.05" "$( [ "$rc" = 0 ] \
  && [ "$(cat "$w/bench-calls")" = "$(printf '%s\n' "q-p1-r1 B01RawEvents.rawEvents frozen -p engine=JDK,WOODSTOX,AALTO,NATIVE" \
     "q-p1-r2 B01RawEvents.rawEvents frozen -p engine=WOODSTOX,AALTO,NATIVE,JDK" "q-p1-r3 B01RawEvents.rawEvents frozen -p engine=AALTO,NATIVE,JDK,WOODSTOX")" ] \
  && grep -q 'ConfirmTool 1.05 bench-results/q-p1-summary.md' "$w/java-calls" && echo 1)" "exit $rc"
rc=$(conf 0 m-x 'B01RawEvents.rawEvents' 3)
check "screening (no declaration): historical default floor 0.80 unchanged" "$( [ "$rc" = 0 ] && grep -q 'ConfirmTool 0.80 ' "$w/java-calls" && echo 1)" "exit $rc"

echo "# failed or interrupted runs are never overwritten"
mkdir -p "$w/bench-results/q-x"; echo interrupted > "$w/bench-results/q-x/jmh.log"; cp tools/benchmark.sh "$w/tools/"
"$w/tools/benchmark.sh" q-x 'B01RawEvents.rawEvents' frozen >/dev/null 2>&1; rc=$?
check "benchmark.sh refuses an existing (interrupted) output directory" "$( [ "$rc" = 2 ] && [ "$(cat "$w/bench-results/q-x/jmh.log")" = interrupted ] && echo 1)" "exit $rc"
echo earlier > "$tmp/q-p4-host-start.txt"
tools/with-host-evidence.sh "$tmp/q-p4" true >/dev/null 2>&1; rc=$?
check "with-host-evidence.sh refuses existing host evidence" "$( [ "$rc" = 2 ] && [ "$(cat "$tmp/q-p4-host-start.txt")" = earlier ] && [ ! -e "$tmp/q-p4-command.txt" ] && echo 1)" "exit $rc"

echo "# runbook (docs/performance/qualification-runbook.md)"
rb=docs/performance/qualification-runbook.md
c=$(grep -E '^tools/confirm\.sh' "$rb")
check "exactly one P1 command: the frozen gate at 1.05" "$( [ "$(printf '%s\n' "$c" | wc -l | tr -d ' ')" = 1 ] \
  && printf '%s\n' "$c" | grep -qE "^tools/confirm\.sh q-p1 'B01RawEvents\.rawEvents' 3 1\.05( |$)" && echo 1)" "$c"
check "DigestOverhead never run with an engine override or inside confirm.sh" \
  "$( ! grep -E '^(tools|java)' "$rb" | grep DigestOverhead | grep -qE 'confirm\.sh|-p engine' && echo 1)"
sc=$(grep -n -m1 '^tools/qualification-scorecard.sh' "$rb" | cut -d: -f1); tz=$(grep -n -m1 '^tar ' "$rb" | cut -d: -f1)
ck=$(grep -n -m1 '^sha256sum qualification-evidence' "$rb" | cut -d: -f1)
check "scorecard generated before the evidence archive and its checksum" "$( [ -n "$sc" ] && [ -n "$tz" ] && [ -n "$ck" ] && [ "$sc" -lt "$tz" ] && [ "$tz" -lt "$ck" ] && echo 1)" "scorecard $sc, tar $tz, sha256sum $ck"
echo "# result: $n checks"
[ $fail = 0 ] && echo "QUALIFICATION TOOLING TESTS PASS" || echo "QUALIFICATION TOOLING TESTS FAIL"
exit $fail
