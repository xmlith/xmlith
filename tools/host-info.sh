#!/usr/bin/env bash
# Captures benchmark host metadata as key: value lines on stdout. Portable: macOS ARM64 and Linux.
#   tools/host-info.sh [--phase start|during|end]
# Env: XMLITH_BENCH_PID  root PID of the running benchmark; its whole process tree (JMH forks included) is
#                           excluded from the interference measurement, so the benchmark's own CPU is not counted.
#      XMLITH_QUALIFICATION_HOST=1  operator declaration that this is the dedicated qualification machine.
# Host class: DEDICATED only on Linux x86-64, not virtualized, with the operator declaration. A virtual machine, a
# shared VPS guest or a Mac is never classified as a dedicated qualification host.
# Interference: "other" CPU = %CPU of every process outside this script's and the benchmark's process trees
# (Linux: measured over 1 s from /proc/<pid>/stat; macOS: ps %CPU, a recent decaying average).
set -uo pipefail
phase=snapshot
if [ "${1:-}" = "--phase" ]; then phase="${2:?phase}"; fi
os=$(uname -s)
kv() { printf '%s: %s\n' "$1" "$2"; }
kv phase "$phase"
kv date "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
kv os "$(uname -srm)"
kv arch "$(uname -m)"
kv hostname_hash "$(hostname | shasum -a 256 | cut -c1-12)"
kv qualification_host_declared "${XMLITH_QUALIFICATION_HOST:-0}"

roots="$$ ${XMLITH_BENCH_PID:-}"
tree() { # pid ppid pairs on stdin; prints all descendants of $1.. (inclusive)
  awk -v roots="$*" 'BEGIN { n = split(roots, r, " "); for (i = 1; i <= n; i++) if (r[i] != "") in_[r[i]] = 1 }
    { pp[$1] = $2 } END { do { ch = 0; for (p in pp) if (!(p in in_) && (pp[p] in in_)) { in_[p] = 1; ch = 1 } } while (ch);
      for (p in in_) print p }'
}

case "$os" in
  Darwin)
    kv cpu_model "$(sysctl -n machdep.cpu.brand_string 2>/dev/null)"
    kv cpu_physical "$(sysctl -n hw.physicalcpu 2>/dev/null)"
    kv cpu_logical "$(sysctl -n hw.logicalcpu 2>/dev/null)"
    kv cpu_perf_levels "$(for l in 0 1; do n=$(sysctl -n hw.perflevel$l.physicalcpu 2>/dev/null) && printf 'perflevel%s=%s(%s) ' "$l" "$n" "$(sysctl -n hw.perflevel$l.name 2>/dev/null)"; done)"
    kv memory_bytes "$(sysctl -n hw.memsize 2>/dev/null)"
    kv memory_total "$(sysctl -n hw.memsize 2>/dev/null)"
    kv swap "$(sysctl -n vm.swapusage 2>/dev/null)"
    kv load_avg "$(sysctl -n vm.loadavg 2>/dev/null | tr -d '{}')"
    kv power_source "$(pmset -g batt 2>/dev/null | head -1 | sed "s/.*'\(.*\)'.*/\1/")"
    kv battery "$(pmset -g batt 2>/dev/null | sed -n 2p | sed 's/^[[:space:]]*//')"
    kv thermal "$(pmset -g therm 2>/dev/null | grep -v '^$' | tr '\n' ' ' | sed 's/  */ /g')"
    kv low_power_mode "$(pmset -g 2>/dev/null | awk '/lowpowermode/ {print $2}')"
    kv frequency_policy "n/a (macOS manages P/E-core frequency; not configurable)"
    vmm=$(sysctl -n kern.hv_vmm_present 2>/dev/null || echo 0)
    [ "$vmm" = "1" ] && virt=vm || virt=none
    excl=" $(ps -Ao pid=,ppid= | tree $roots | tr '\n' ' ') "
    procs=$(ps -Ao pid=,pcpu=,comm= 2>/dev/null)
    ;;
  Linux)
    kv cpu_model "$(grep -m1 'model name' /proc/cpuinfo | cut -d: -f2- | sed 's/^ //')"
    kv cpu_topology "$(lscpu 2>/dev/null | grep -E '^(Socket|Core|Thread|NUMA node\(s\))' | tr -s ' ' | tr '\n' ';')"
    kv cpu_logical "$(nproc)"
    kv memory "$(grep -E 'MemTotal|MemAvailable' /proc/meminfo | tr -s ' ' | tr '\n' ';')"
    kv memory_total "$(awk '/^MemTotal/ {print $2 * 1024}' /proc/meminfo)"
    kv swap "$(grep -E 'SwapTotal|SwapFree' /proc/meminfo | tr -s ' ' | tr '\n' ';')"
    kv load_avg "$(cut -d' ' -f1-3 /proc/loadavg)"
    ac=$(cat /sys/class/power_supply/A*/online 2>/dev/null | head -1)
    if [ "$ac" = "1" ]; then power=AC; elif [ "$ac" = "0" ]; then power=battery
    elif ! ls /sys/class/power_supply/BAT* >/dev/null 2>&1; then power="mains (no battery present)"; else power=unknown; fi
    kv power_source "$power"
    kv low_power_mode "n/a"
    kv frequency_policy "governor=$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null || echo n/a) boost=$(cat /sys/devices/system/cpu/cpufreq/boost 2>/dev/null || cat /sys/devices/system/cpu/intel_pstate/no_turbo 2>/dev/null || echo n/a)"
    kv thermal "$(for z in /sys/class/thermal/thermal_zone*/temp; do [ -r "$z" ] && printf '%s ' "$(( $(cat "$z") / 1000 ))C"; done)"
    # tools/virt-status.sh: "none" only when systemd-detect-virt establishes it (prints "none", exits non-zero);
    # unavailable or undetermined is "unknown (...)", never bare metal. A hypervisor CPU flag overrides "none".
    virt=$("$(dirname "$0")/virt-status.sh")
    grep -qw hypervisor /proc/cpuinfo 2>/dev/null && [ "$virt" = "none" ] && virt="vm (hypervisor cpu flag)"
    # per-process CPU over 1 s from /proc/<pid>/stat (fields after "(comm) ": state=1 ppid=2 utime=12 stime=13)
    snap() { for f in /proc/[0-9]*/stat; do s=$(cat "$f" 2>/dev/null) || continue; p=${s%% *}; r=${s##*) }; echo "$p $r"; done; }
    a=$(snap); sleep 1; b=$(snap)
    tck=$(getconf CLK_TCK)
    excl=" $(echo "$b" | awk '{print $1, $3}' | tree $roots | tr '\n' ' ') "
    procs=$( { echo "$a" | awk '{print "A", $1, $13 + $14}'; echo "$b" | awk '{print "B", $1, $13 + $14}'; } \
      | awk -v t="$tck" '$1 == "A" {a[$2] = $3; next} {d = $3 - ($2 in a ? a[$2] : $3); printf "%s %.1f %s\n", $2, d * 100 / t, "pid" $2}')
    for p in $(echo "$procs" | sort -k2 -rn | head -5 | awk '{print $1}'); do
      procs=$(echo "$procs" | awk -v p="$p" -v c="$(cat /proc/$p/comm 2>/dev/null || echo '?')" '$1 == p {$3 = c} {print}')
    done
    ;;
  *) virt=unknown; excl=" "; procs="" ;;
esac
kv virtualization "$virt"
kv top_processes "$(echo "$procs" | sort -k2 -rn | head -6 | awk '{printf "%s%%:%s; ", $2, $3}')"
other=$(echo "$procs" | awk -v ex="$excl" '{ if (index(ex, " " $1 " ") == 0) s += $2 } END {printf "%.1f", s + 0}')
bench=$(echo "$procs" | awk -v ex="$excl" '{ if (index(ex, " " $1 " ") > 0) s += $2 } END {printf "%.1f", s + 0}')
busy=$(echo "$procs" | awk -v ex="$excl" '{ if (index(ex, " " $1 " ") == 0 && $2 > 50) printf "%s(%s%%) ", $3, $2 }')
kv other_cpu_pct "$other"
kv excluded_cpu_pct "$bench"
kv top_other_processes "$(echo "$procs" | awk -v ex="$excl" '{ if (index(ex, " " $1 " ") == 0) print }' | sort -k2 -rn | head -5 | awk '{printf "%s%%:%s; ", $2, $3}')"

# CPU is used instead. Always: AC power, no running VM, no other process > 50 % and others together <= 100 % CPU.
reasons=""
if [ "$phase" != "during" ]; then
  load1=$(uptime | sed 's/.*load averages*: *//' | tr -d ',' | awk '{print $1}')
  awk -v l="$load1" 'BEGIN{exit !(l >= 1.5)}' && reasons="${reasons}load1=$load1; "
fi
if [ "$os" = Darwin ]; then
  pmset -g batt 2>/dev/null | head -1 | grep -q "AC Power" || reasons="${reasons}on battery; "
  pgrep -f com.apple.Virtualization.VirtualMachine >/dev/null 2>&1 && reasons="${reasons}virtual machine running; "
else
  [ "${power:-}" = "battery" ] && reasons="${reasons}on battery; "
  pgrep -f 'qemu-system|VBoxHeadless|vmware-vmx|firecracker' >/dev/null 2>&1 && reasons="${reasons}virtual machine running; "
fi
[ -n "$busy" ] && reasons="${reasons}busy: $busy; "
awk -v o="$other" 'BEGIN{exit !(o > 100)}' && reasons="${reasons}other processes ${other}% CPU; "
kv screening_suitability "$([ -z "$reasons" ] && echo SUITABLE || echo "UNSUITABLE ($reasons)")"
kv interference "$([ -z "$reasons" ] && echo NONE || echo "$reasons")"
arch=$(uname -m)
if [ "$os" = Linux ] && [ "$arch" = x86_64 ] && [ "$virt" = "none" ] && [ "${XMLITH_QUALIFICATION_HOST:-0}" = "1" ]; then
  kv host_class DEDICATED
else
  kv host_class "SCREENING (os=$os arch=$arch virtualization=$virt; dedicated qualification requires bare-metal Linux x86-64 and XMLITH_QUALIFICATION_HOST=1)"
fi
