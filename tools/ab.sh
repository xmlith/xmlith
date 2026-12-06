#!/usr/bin/env bash
# Controlled interleaved A/B for development on hosts that cannot qualify.
#   tools/ab.sh <label> <jarA> <jarB> [rounds=5] [workloads]
# workloads: space-separated <workload>:<fixture> (workload raw | p3-3 | p3-20); default = the P1 set (raw) + P3 rows.
# Per round, every workload runs in a fresh JVM for A and B (order alternates AB / BA per round) plus an Aalto
# reference (drift control); each records wall-clock throughput, process CPU, allocation (timed mode) and
# instructions retired per operation ((I(n) - I(2)) / (n - 2), cancelling JVM start-up). Results never qualify a
# gate: they compare two builds under identical conditions. Output: bench-results/<label>/ab.csv + summary.md.
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; ja="$2"; jb="$3"; rounds="${4:-5}"
wl="${5:-raw:C02-100K raw:C02-1M raw:C03-10M raw:C03-100M raw:C04-100M raw:C05-100M raw:C06-100M p3-3:C03-10M p3-3:C03-100M p3-20:C03-10M p3-20:C03-100M}"
out="bench-results/$label"
[ -e "$out" ] && { echo "refusing to overwrite $out" >&2; exit 2; }
mkdir -p "$out"
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
for side in A B; do
  j=$([ $side = A ] && echo "$ja" || echo "$jb")
  mkdir -p "$tmp/$side"; cp "$j" "$tmp/$side/b.jar"
  javac -cp "$tmp/$side/b.jar" -d "$tmp/$side" tools/ab/AbLoop.java
done
{
  echo "date: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "jarA: $ja sha256=$(shasum -a 256 "$ja" | cut -d' ' -f1)"
  echo "jarB: $jb sha256=$(shasum -a 256 "$jb" | cut -d' ' -f1)"
  echo "rounds: $rounds"
  echo "workloads: $wl"
  echo "java: $(java -version 2>&1 | head -1)"
  tools/host-info.sh
} > "$out/environment.txt"
echo "round,side,workload,engine,fixture,ops,wall_ns,cpu_ns,alloc,bytes,instr_per_op" > "$out/ab.csv"
jvm=(java -Xms2g -Xmx2g -XX:+UseParallelGC)
instr() { # <side> <workload> <engine> <fixture> <n>
  if [ "$(uname -s)" = Darwin ]; then
    /usr/bin/time -l "${jvm[@]}" -cp "$tmp/$1:$tmp/$1/b.jar" AbLoop count "$2" "$3" "$4" "$5" 2>&1 >/dev/null | awk '/instructions retired/ {print $1}'
  else
    perf stat -x, -e instructions:u "${jvm[@]}" -cp "$tmp/$1:$tmp/$1/b.jar" AbLoop count "$2" "$3" "$4" "$5" 2>&1 >/dev/null | awk -F, '/instructions/ {print $1}'
  fi
}
measure() { # <round> <side> <engine> <workload> <fixture>
  local sdir=$([ "$2" = R ] && echo A || echo "$2")
  local size n line i2 in ipo
  size=$(stat -f%z "testdata/generated/m0-v1/$5.xml" 2>/dev/null || stat -c%s "testdata/generated/m0-v1/$5.xml")
  n=$(( 200000000 / size )); [ $n -lt 12 ] && n=12; [ $n -gt 4000 ] && n=4000
  line=$("${jvm[@]}" -cp "$tmp/$sdir:$tmp/$sdir/b.jar" AbLoop time "$4" "$3" "$5" 4 6 | grep '^result')
  i2=$(instr "$sdir" "$4" "$3" "$5" 2); in=$(instr "$sdir" "$4" "$3" "$5" "$n")
  ipo=$(( (in - i2) / (n - 2) ))
  echo "$line" | awk -v r="$1" -v s="$2" -v w="$4" -v e="$3" -v f="$5" -v ipo="$ipo" '{
    for (i = 2; i <= NF; i++) { split($i, kv, "="); v[kv[1]] = kv[2] }
    printf "%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s\n", r, s, w, e, f, v["ops"], v["wall_ns"], v["cpu_ns"], v["alloc"], v["bytes"], ipo }' >> "$out/ab.csv"
}
for ((r=1; r<=rounds; r++)); do
  if (( r % 2 )); then sides=(A B R); else sides=(B A R); fi
  echo "round $r/$rounds (${sides[*]})"
  for s in "${sides[@]}"; do
    for w in $wl; do
      eng=NATIVE; [ "$s" = R ] && eng=AALTO
      measure "$r" "$s" "$eng" "${w%%:*}" "${w##*:}"
    done
  done
done
java tools/ab/AbSummary.java "$out/ab.csv" > "$out/summary.md"
cat "$out/summary.md"
