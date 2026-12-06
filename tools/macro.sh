#!/usr/bin/env bash
# Macro runs with external peak-RSS measurement; contender order rotated per round (MacOS ARM64 + Linux x64).
#   tools/macro.sh <label> <fixture> [rounds] [engines...]
# RSS is normalized to bytes: macOS `/usr/bin/time -l` reports bytes, GNU time `-v` reports KiB.
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; fixture="$2"; rounds="${3:-5}"; shift $(( $# >= 3 ? 3 : $# ))
engines=("${@:-JDK WOODSTOX AALTO NATIVE}"); read -r -a engines <<< "${engines[*]}"
out="bench-results/${label}"; mkdir -p "$out"
jar=xmlith-benchmarks/target/benchmarks.jar
[ -f "$jar" ] || { echo "build first (tools/benchmark.sh builds and records provenance)" >&2; exit 2; }
case "$(uname -s)" in
  Darwin) timecmd=(/usr/bin/time -l) ;;
  Linux)
    [ -x /usr/bin/time ] || { echo "GNU time (/usr/bin/time) required on Linux" >&2; exit 2; }
    timecmd=(/usr/bin/time -v) ;;
  *) echo "unsupported OS" >&2; exit 2 ;;
esac
rss_bytes() { # <time-output-file>
  case "$(uname -s)" in
    Darwin) awk '/maximum resident set size/ {print $1}' "$1" ;;
    Linux)  awk -F: '/Maximum resident set size/ {gsub(/ /, "", $2); print $2 * 1024}' "$1" ;;
  esac
}
{
  echo "date: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "git_commit: $(git rev-parse HEAD)"
  echo "git_dirty_files: $(git status --porcelain | wc -l | tr -d ' ')"
  echo "jar_sha256: $(shasum -a 256 "$jar" | cut -d' ' -f1)"
  echo "jvm: -Xms512m -Xmx512m -XX:+UseParallelGC"
  echo "time_command: ${timecmd[*]} (rss normalized to bytes)"
  tools/host-info.sh
} > "$out/environment-$fixture.txt"
for ((r=0; r<rounds; r++)); do
  n=${#engines[@]}
  for ((k=0; k<n; k++)); do
    e=${engines[$(( (k + r) % n ))]}
    "${timecmd[@]}" java -Xms512m -Xmx512m -XX:+UseParallelGC -cp "$jar" io.github.xmlith.bench.MacroRun "$e" "$fixture" 1 1 \
      >> "$out/macro-$fixture.csv" 2> "$out/time-$e-$fixture-$r.txt"
    echo "rss,$e,$fixture,$r,$(rss_bytes "$out/time-$e-$fixture-$r.txt")" >> "$out/macro-$fixture.csv"
  done
done
echo "wrote $out/macro-$fixture.csv"
