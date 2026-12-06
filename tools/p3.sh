#!/usr/bin/env bash
# P3 selective-extraction measurement and confirmation (protocol P3-v1, docs/performance/methodology.md).
#   tools/p3.sh <label> [runs=3] [quick|frozen]
# One provenance record and one correctness preflight per label, then <runs> runs. Each run executes one JMH
# invocation per engine (JDK, WOODSTOX, AALTO hand StAX; NATIVE projection incl. no-pushdown and StAX-adapter rows)
# in an order rotated per run, so the native engine is not always measured last (JMH runs benchmark classes in
# name order, so a single invocation could not rotate it). Start times are recorded and P3Report verifies that the
# executed order equals the requested rotation and that each log contains only its engine.
# Env: ALLOW_DIRTY=1 permits a dirty tree (report cannot qualify).
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; runs="${2:-3}"; mode="${3:-frozen}"
out="bench-results/${label}"
if [ -e "$out" ]; then
  echo "refusing to overwrite existing results in $out (historical evidence is immutable)" >&2; exit 2
fi
case "$mode" in
  quick)  opts=(-f 1 -wi 2 -w 1 -i 3 -r 1) ;;
  frozen) opts=() ;;
  *) echo "mode must be quick|frozen" >&2; exit 2 ;;
esac
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
dirty=$(git status --porcelain -- . ':(exclude)bench-results' | wc -l | tr -d ' ')
if [ "$dirty" != "0" ] && [ "${ALLOW_DIRTY:-0}" != "1" ]; then
  echo "working tree has $dirty uncommitted changes; commit first or set ALLOW_DIRTY=1" >&2; exit 2
fi
mkdir -p "$out"
./mvnw -B -q -o install -DskipTests 2>/dev/null || ./mvnw -B -q install -DskipTests
jar=xmlith-benchmarks/target/benchmarks.jar
jar_sha=$(sha "$jar")
manifest=testdata/manifests/m0-v1.json
competitors=""
for f in $(unzip -Z1 "$jar" | grep -E '^META-INF/maven/.*/pom.properties$' | grep -v io.github.xmlith); do
  competitors+="$(unzip -p "$jar" "$f" | awk -F= '/^groupId/ {g=$2} /^artifactId/ {a=$2} /^version/ {v=$2} END {printf "%s:%s:%s", g, a, v}') "
done
{
  echo "date: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "protocol: P3-v1"
  echo "git_commit: $(git rev-parse HEAD)"
  echo "git_dirty_files: $dirty"
  echo "git_diff_sha256: $(git diff HEAD | shasum -a 256 | cut -d' ' -f1)"
  echo "jar: $jar"
  echo "jar_sha256: $jar_sha"
  echo "fixture_manifest: $manifest"
  echo "fixture_manifest_sha256: $(sha "$manifest")"
  echo "java: $(java -version 2>&1 | tr '\n' ' ')"
  echo "jvm_flags: $(java -XX:+PrintCommandLineFlags -version 2>&1 | head -1)"
  echo "competitors: $competitors JDK-builtin-StAX($(java -version 2>&1 | head -1))"
  echo "backend: scalar (only backend in this build)"
  echo "mode: $mode"
  echo "command: per engine: java -jar $jar <B03Project.|B03ProjectNative.> -p engine=<E> ${opts[*]} -prof gc -prof io.github.xmlith.bench.CpuProfiler"
  tools/host-info.sh
} > "$out/environment.txt"
grep -E '^(git_commit|jar_sha256|fixture_manifest_sha256|screening_suitability|host_class)' "$out/environment.txt"

java -cp "$jar" io.github.xmlith.bench.P3Preflight "$out" C03-10M C03-100M > "$out/preflight-p3.log" 2>&1 \
  || { echo "P3 PREFLIGHT FAILED (see $out/preflight-p3.log); no timing run" >&2; exit 1; }

tools/host-info.sh --phase start > "$out/host-start.txt"
order=(JDK WOODSTOX AALTO NATIVE)
dirs=()
for ((r=0; r<runs; r++)); do
  d="$out/run$((r+1))"; mkdir -p "$d"; dirs+=("$d")
  rot=(); for ((k=0; k<${#order[@]}; k++)); do rot+=("${order[$(( (k + 3 * r) % ${#order[@]} ))]}"); done
  echo "requested: $(IFS=,; echo "${rot[*]}")" > "$d/order.txt"
  echo "run $((r+1))/$runs engine order: ${rot[*]}"
  for e in "${rot[@]}"; do
    if [ "$e" = NATIVE ]; then re='B03ProjectNative\.'; else re='B03Project\.project'; fi
    echo "started $e: $(date +%s%N 2>/dev/null | grep -v N || python3 -c 'import time; print(time.time_ns())')" >> "$d/order.txt"
    java -jar "$jar" "$re" -p engine="$e" "${opts[@]}" -prof gc -prof io.github.xmlith.bench.CpuProfiler \
      -rf json -rff "$d/jmh-$e.json" > "$d/jmh-$e.log" 2>&1 &
    bench_pid=$!
    tools/host-monitor.sh "$d/host-during-$e.txt" "$bench_pid" "${HOST_SAMPLE_SECONDS:-15}" &
    mon_pid=$!
    rc=0; wait "$bench_pid" || rc=$?
    wait "$mon_pid" || true
    [ "$rc" = 0 ] || { echo "JMH failed for $e (exit $rc), see $d/jmh-$e.log" >&2; exit "$rc"; }
    [ "$(sha "$jar")" = "$jar_sha" ] || { echo "jar changed during the run" >&2; exit 1; }
    [ "$(git rev-parse HEAD)" = "$(awk '/^git_commit:/ {print $2}' "$out/environment.txt")" ] || { echo "HEAD moved" >&2; exit 1; }
  done
done
tools/host-info.sh --phase end > "$out/host-end.txt"
java -cp "$jar" io.github.xmlith.bench.P3Report "$out" "${dirs[@]}"
