#!/usr/bin/env bash
# P4-v1 macro rows (informational; docs/performance/methodology.md): C03-100M, NATIVE vs PROVIDER_DIRECT, one JVM per
# row and round (row order rotated), external peak RSS, managed high-water, GC counts.
#   tools/p4-macro.sh <label> [rounds=3] [fixture=C03-100M]
# RSS is normalized to bytes: macOS `/usr/bin/time -l` reports bytes, GNU time `-v` reports KiB.
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; rounds="${2:-3}"; fixture="${3:-C03-100M}"
out="bench-results/${label}"
[ -e "$out" ] && { echo "refusing to overwrite $out (historical evidence is immutable)" >&2; exit 2; }
if [ -n "$(git status --porcelain -- . ':(exclude)bench-results')" ] && [ "${ALLOW_DIRTY:-0}" != "1" ]; then
  echo "working tree is dirty; commit first" >&2; exit 2
fi
./mvnw -B -q -o install -DskipTests 2>/dev/null || ./mvnw -B -q install -DskipTests
jar=xmlith-benchmarks/target/benchmarks.jar
case "$(uname -s)" in
  Darwin) timecmd=(/usr/bin/time -l) ;;
  Linux)
    [ -x /usr/bin/time ] || { echo "GNU time (/usr/bin/time) required on Linux" >&2; exit 2; }
    timecmd=(/usr/bin/time -v) ;;
  *) echo "unsupported OS" >&2; exit 2 ;;
esac
rss_bytes() {
  case "$(uname -s)" in
    Darwin) awk '/maximum resident set size/ {print $1}' "$1" ;;
    Linux)  awk -F: '/Maximum resident set size/ {gsub(/ /, "", $2); print $2 * 1024}' "$1" ;;
  esac
}
mkdir -p "$out"
{
  echo "date: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "git_commit: $(git rev-parse HEAD)"
  echo "git_dirty_files: $(git status --porcelain -- . ':(exclude)bench-results' | wc -l | tr -d ' ')"
  echo "jar_sha256: $(shasum -a 256 "$jar" | cut -d' ' -f1)"
  echo "jvm: -Xms512m -Xmx512m -XX:+UseParallelGC; warmups=1 runs=3 per process"
  echo "time_command: ${timecmd[*]} (rss normalized to bytes)"
  tools/host-info.sh
} > "$out/environment.txt"
rows=(NATIVE PROVIDER_DIRECT)
for ((r=0; r<rounds; r++)); do
  for ((k=0; k<2; k++)); do
    e=${rows[$(( (k + r) % 2 ))]}
    "${timecmd[@]}" java -Xms512m -Xmx512m -XX:+UseParallelGC -cp "$jar" io.github.xmlith.bench.P4Macro "$e" "$fixture" 1 3 \
      >> "$out/p4macro.csv" 2> "$out/time-$e-$r.txt"
    echo "rss,$e,$fixture,$r,$(rss_bytes "$out/time-$e-$r.txt")" >> "$out/p4macro.csv"
  done
done
echo "wrote $out/p4macro.csv"
