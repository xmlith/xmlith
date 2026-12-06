#!/usr/bin/env bash
# Formal qualification preflight (docs/performance/qualification.md –): environment and candidate
# verification on the designated host. Read-only: changes nothing on the host. One PASS/FAIL/INFO line per check; exit 1
# if any check FAILs. The dedicated-host decision of each campaign is still taken from its own host snapshots
# (tools/host-info.sh), never from this script.
#   tools/qualification-preflight.sh [manifest=$CANDIDATE_MANIFEST]
set -uo pipefail
cd "$(dirname "$0")/.."
. tools/candidate.env
manifest=${1:-$CANDIDATE_MANIFEST}
fail=0
ok() { printf 'PASS  %-34s %s\n' "$1" "$2"; }
no() { printf 'FAIL  %-34s %s\n' "$1" "$2"; fail=1; }
info() { printf 'INFO  %-34s %s\n' "$1" "$2"; }
chk() { if [ "$2" = 1 ]; then ok "$1" "$3"; else no "$1" "$3"; fi; }

echo "# environment"
os=$(uname -s); arch=$(uname -m)
chk "os Linux" "$([ "$os" = Linux ] && echo 1)" "$os $(uname -r)"
chk "arch x86_64" "$([ "$arch" = x86_64 ] && echo 1)" "$arch"
virt=$(tools/virt-status.sh)  # "none" only when established; unavailable/undetermined fails closed
chk "bare metal (systemd-detect-virt)" "$([ "$virt" = none ] && echo 1)" "$virt"
if [ "$os" = Linux ] && command -v lscpu >/dev/null; then
  phys=$(lscpu -p=Core,Socket 2>/dev/null | grep -v '^#' | sort -u | wc -l | tr -d ' ')
  logical=$(nproc); smt=$(cat /sys/devices/system/cpu/smt/active 2>/dev/null || echo unknown)
  boost=$(cat /sys/devices/system/cpu/cpufreq/boost 2>/dev/null || cat /sys/devices/system/cpu/intel_pstate/no_turbo 2>/dev/null | sed 's/^/no_turbo=/' || echo unknown)
else
  phys=$(sysctl -n hw.physicalcpu 2>/dev/null || echo 0); logical=$(sysctl -n hw.logicalcpu 2>/dev/null || echo 0); smt=n/a; boost=n/a
fi
chk ">= 8 physical cores" "$([ "${phys:-0}" -ge 8 ] && echo 1)" "physical $phys, logical $logical"
info "SMT active / boost" "$smt / $boost (recorded, not judged)"
if [ -r /proc/meminfo ]; then
  memk=$(awk '/^MemTotal:/{print $2}' /proc/meminfo); swapused=$(awk '/^SwapTotal:/{t=$2} /^SwapFree:/{f=$2} END{print t-f}' /proc/meminfo)
else
  memk=$(( $(sysctl -n hw.memsize 2>/dev/null || echo 0) / 1024 )); swapused=unknown
fi
chk ">= 32 GiB RAM" "$([ "${memk:-0}" -ge $((32 * 1024 * 1024 - 512 * 1024)) ] && echo 1)" "$((memk / 1024 / 1024)) GiB"
chk "swap unused" "$([ "$swapused" = 0 ] && echo 1)" "swap used ${swapused} KiB"
freek=$(df -Pk . | awk 'NR==2{print $4}')
chk ">= 250 GiB free (data volume)" "$([ "${freek:-0}" -ge $((250 * 1024 * 1024)) ] && echo 1)" "$((freek / 1024 / 1024)) GiB free on $(df -P . | awk 'NR==2{print $6}')"
govs=$(cat /sys/devices/system/cpu/cpu*/cpufreq/scaling_governor 2>/dev/null | sort -u | tr '\n' ' ')
chk "governor performance (all CPUs)" "$([ "$govs" = "performance " ] && echo 1)" "${govs:-unavailable}"
chk "XMLITH_QUALIFICATION_HOST=1" "$([ "${XMLITH_QUALIFICATION_HOST:-0}" = 1 ] && echo 1)" "operator declaration ${XMLITH_QUALIFICATION_HOST:-unset}"
jv=$(java -version 2>&1 | head -1)
chk "JDK 21 on PATH" "$(echo "$jv" | grep -q '"21\.' && echo 1)" "$jv"
info "JAVA25_HOME (spot check)" "${JAVA25_HOME:-unset}"
chk "GNU time (/usr/bin/time -v)" "$(/usr/bin/time -v true >/dev/null 2>&1 && echo 1)" "/usr/bin/time"
for c in git python3 docker; do chk "$c" "$(command -v $c >/dev/null && echo 1)" "$(command -v $c || echo missing)"; done
chk "sha256sum or shasum" "$( (command -v sha256sum || command -v shasum) >/dev/null && echo 1)" "$(command -v sha256sum || command -v shasum || echo missing)"
chk "docker daemon reachable" "$(docker info >/dev/null 2>&1 && echo 1)" "$(docker info --format '{{.ServerVersion}}' 2>/dev/null || echo unreachable)"
hc=$(tools/host-info.sh --phase start 2>/dev/null | awk -F': ' '/^host_class:/{print $2}')
chk "host-info host_class DEDICATED" "$(echo "$hc" | grep -q '^DEDICATED' && echo 1)" "$hc"
sus=$(tools/host-info.sh --phase start 2>/dev/null | awk -F': ' '/^screening_suitability:/{print $2}')
chk "no interference now" "$(echo "$sus" | grep -q '^SUITABLE' && echo 1)" "$sus"
[ -f xmlith-benchmarks-vtd/pom.xml ] && info "VTD-XML harness (P6)" "present: $( (cat xmlith-benchmarks-vtd/pom.xml xmlith-benchmarks-vtd/src/main/java/io/github/xmlith/bench/vtd/VtdRow.java 2>/dev/null) | (sha256sum 2>/dev/null || shasum -a 256) | cut -c1-64) (compare with docs/performance/qualification-package.md)" \
  || no "VTD-XML harness (P6)" "absent: P6 would be INCOMPLETE (docs/performance/qualification-package.md §VTD-XML)"

echo "# candidate"
info "candidate manifest" "$manifest ($( (sha256sum "$manifest" 2>/dev/null || shasum -a 256 "$manifest" 2>/dev/null) | cut -c1-64))"
info "candidate commit" "${CANDIDATE:-not recorded in this repository (identity = manifest)}"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  info "checkout" "$(git rev-parse HEAD) ($(git rev-parse --abbrev-ref HEAD))"
  if [ -n "$CANDIDATE" ] && git cat-file -e "$CANDIDATE^{commit}" 2>/dev/null; then
    chk "candidate is an ancestor of HEAD" "$(git merge-base --is-ancestor "$CANDIDATE" HEAD 2>/dev/null && echo 1)" "$CANDIDATE"
    d=$(git diff --name-only "$CANDIDATE" HEAD 2>/dev/null | grep -v -E "$NON_CANDIDATE_RE" | wc -l | tr -d ' ')
    chk "no candidate-tree change since" "$([ "$d" = 0 ] && echo 1)" "$d file(s) outside records/tooling differ"
  fi
  dirty=$(git status --porcelain -- . ':(exclude)bench-results' | wc -l | tr -d ' ')  # campaign outputs excluded
  chk "clean working tree" "$([ "$dirty" = 0 ] && echo 1)" "$dirty uncommitted path(s)"
else
  info "checkout" "no git metadata (unpacked package): manifest check only"
fi
if [ -f "$manifest" ]; then
  r=$(tools/production-manifest.sh verify "$manifest" 2>&1 | tail -1)
  chk "production manifest" "$(echo "$r" | grep -q '^IDENTICAL' && echo 1)" "$r"
else
  no "production manifest" "missing $manifest"
fi
echo "# result"
if [ $fail = 0 ]; then echo "PREFLIGHT PASS"; else echo "PREFLIGHT FAIL (not a formal qualification host or candidate)"; fi
exit $fail
