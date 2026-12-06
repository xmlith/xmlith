#!/usr/bin/env bash
# Runs JMH benchmarks with build provenance, correctness preflight and the fail-closed report.
#   tools/benchmark.sh <label> <jmh-regex> [quick|frozen] [extra JMH args...]
# quick  = screening during development: 1 fork, 2x1s warmup, 3x1s measurement
# frozen = protocol defaults compiled into the benchmark classes (3 forks, 5x2s, 8x2s)
# Env: PREFLIGHT_FIXTURES (default: frozen P1 set + C01-1K for frozen, C01-1K C02-100K for quick)
#      ALLOW_DIRTY=1 permits a dirty working tree (the report is then marked DIRTY and cannot qualify)
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; regex="$2"; mode="${3:-quick}"; shift $(( $# >= 3 ? 3 : $# ))
out="bench-results/${label}"
if [ -e "$out" ]; then  # any earlier attempt, including a failed or interrupted one, is evidence
  echo "refusing to overwrite existing results in $out (historical evidence is immutable; move a failed or interrupted run aside)" >&2; exit 2
fi
mkdir -p "$out"
case "$mode" in
  quick)  opts=(-f 1 -wi 2 -w 1 -i 3 -r 1); pf_default="C01-1K C02-100K" ;;
  frozen) opts=(); pf_default="C01-1K C02-100K C02-1M C03-10M C03-100M C04-100M C05-100M C06-100M" ;;
  *) echo "mode must be quick|frozen" >&2; exit 2 ;;
esac
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }

dirty=$(git status --porcelain -- . ':(exclude)bench-results' | wc -l | tr -d ' ')
if [ "$dirty" != "0" ] && [ "${ALLOW_DIRTY:-0}" != "1" ]; then
  echo "working tree has $dirty uncommitted changes; commit first or set ALLOW_DIRTY=1 (result marked DIRTY)" >&2
  exit 2
fi
./mvnw -B -q -o install -DskipTests 2>/dev/null || ./mvnw -B -q install -DskipTests
jar=${BENCH_JAR:-xmlith-benchmarks/target/benchmarks.jar}
jar_sha=$(sha "$jar")
manifest=testdata/manifests/m0-v1.json
cmd=(java -jar "$jar" "$regex" "${opts[@]}" "$@" -prof gc -prof io.github.xmlith.bench.CpuProfiler -rf json -rff "$out/jmh.json")
competitors=""
for f in $(unzip -Z1 "$jar" | grep -E '^META-INF/maven/.*/pom.properties$' | grep -v io.github.xmlith); do
  competitors+="$(unzip -p "$jar" "$f" | awk -F= '/^groupId/ {g=$2} /^artifactId/ {a=$2} /^version/ {v=$2} END {printf "%s:%s:%s", g, a, v}') "
done
{
  echo "date: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "git_commit: $(git rev-parse HEAD)"
  echo "git_dirty_files: $dirty"
  echo "git_diff_sha256: $(git diff HEAD | shasum -a 256 | cut -d' ' -f1)"
  echo "jar: $jar"
  echo "jar_sha256: $jar_sha"
  echo "fixture_manifest: $manifest"
  echo "fixture_manifest_sha256: $(sha "$manifest")"
  echo "java: $(java -version 2>&1 | tr '\n' ' ')"
  echo "java_home: ${JAVA_HOME:-$(dirname "$(dirname "$(command -v java)")")}"
  echo "jvm_flags: $(java -XX:+PrintCommandLineFlags -version 2>&1 | head -1)"
  echo "competitors: $competitors JDK-builtin-StAX($(java -version 2>&1 | head -1))"
  echo "backend: scalar (only backend in this build)"
  echo "mode: $mode"
  echo "command: ${cmd[*]}"
  echo "mode: $mode"
  tools/host-info.sh
} > "$out/environment.txt"
grep -E '^(git_commit|jar_sha256|fixture_manifest_sha256|screening_suitability|host_class)' "$out/environment.txt"

java -cp "$jar" io.github.xmlith.bench.Preflight "$out" ${PREFLIGHT_FIXTURES:-$pf_default} > "$out/preflight.log" 2>&1 \
  || { echo "PREFLIGHT FAILED (see $out/preflight.log); no timing run" >&2; exit 1; }

# host suitability at start, during (sampled, benchmark process tree excluded) and end
tools/host-info.sh --phase start > "$out/host-start.txt"
"${cmd[@]}" > "$out/jmh.log" 2>&1 &
bench_pid=$!
tools/host-monitor.sh "$out/host-during.txt" "$bench_pid" "${HOST_SAMPLE_SECONDS:-15}" &
mon_pid=$!
rc=0; wait "$bench_pid" || rc=$?
wait "$mon_pid" || true
tools/host-info.sh --phase end > "$out/host-end.txt"
[ "$rc" = 0 ] || { echo "JMH failed (exit $rc), see $out/jmh.log" >&2; exit "$rc"; }

[ "$(sha "$jar")" = "$jar_sha" ] || { echo "jar changed during the run: provenance inconsistent" >&2; exit 1; }
[ "$(git rev-parse HEAD)" = "$(awk '/^git_commit:/ {print $2}' "$out/environment.txt")" ] \
  || { echo "HEAD moved during the run: provenance inconsistent" >&2; exit 1; }
java -cp "$jar" io.github.xmlith.bench.ReportTool "$out/jmh.json" "$out" --jar "$jar"
