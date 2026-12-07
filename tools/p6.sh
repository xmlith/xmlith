#!/usr/bin/env bash
# P6 indexed-query measurement (protocol P6-v1, docs/performance/methodology.md).
#   tools/p6.sh <label> [quick|frozen]
# 1. P6 equivalence preflight with every row (VTD_XML from the isolated harness when present) -> <label>-preflight.
# 2. B06QueryRepeat (gated) in <mode> for NATIVE_INDEXED, JDK_DOM_XPATH, SAXON_HE; VTD_XML from the isolated
#    xmlith-benchmarks-vtd jar (GPL-2.0, local only, never distributed; its harness source SHA-256 is recorded).
#    Reported workloads (QueryOnly, Build, FirstResult, Streaming) in quick mode, labelled as such.
# 3. P56Report p6 (fail-closed: a missing VTD run makes P6 INCOMPLETE).
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; mode="${2:-frozen}"
pre="bench-results/${label}-preflight"
if [ -e "$pre" ] || [ -e "bench-results/${label}-summary.md" ]; then
  echo "refusing to overwrite existing results for $label (historical evidence is immutable)" >&2; exit 2
fi
if [ -n "$(git status --porcelain -- . ':(exclude)bench-results')" ] && [ "${ALLOW_DIRTY:-0}" != "1" ]; then
  echo "working tree is dirty; commit first" >&2; exit 2
fi
./mvnw -B -q -o install -DskipTests 2>/dev/null || ./mvnw -B -q install -DskipTests
jar=xmlith-benchmarks/target/benchmarks.jar
vtd=""
if [ -f xmlith-benchmarks-vtd/pom.xml ]; then
  ./mvnw -B -q -o -f xmlith-benchmarks-vtd/pom.xml package -DskipTests   # local-only harness, outside the reactor
  vtd=xmlith-benchmarks-vtd/target/benchmarks-vtd.jar
fi
tmp_pre=$(mktemp -d)
java -Xmx4g -cp "${vtd:-$jar}" io.github.xmlith.bench.P6Preflight "$tmp_pre" > "$tmp_pre/preflight.log" 2>&1 || {
  echo "P6 PREFLIGHT FAILED (see $tmp_pre); no timing run" >&2; exit 1; }
if [ -n "$vtd" ]; then
  { echo "vtd_harness: isolated, local only, not distributed (GPL-2.0 dependency)"
    echo "vtd_xml_jar_sha256: $(shasum -a 256 ~/.m2/repository/com/ximpleware/vtd-xml/2.13.4/vtd-xml-2.13.4.jar | cut -d' ' -f1)"
    for f in xmlith-benchmarks-vtd/pom.xml xmlith-benchmarks-vtd/src/main/java/io/github/xmlith/bench/vtd/VtdRow.java; do
      echo "harness_source_sha256 $f: $(shasum -a 256 "$f" | cut -d' ' -f1)"; done
    echo "benchmarks_vtd_jar_sha256: $(shasum -a 256 "$vtd" | cut -d' ' -f1)"; } > "$tmp_pre/vtd-harness.txt"
fi
mkdir -p "$pre"; cp "$tmp_pre"/* "$pre"/; rm -rf "$tmp_pre"
PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-repeat" 'B06Query\.B06QueryRepeat\.run' "$mode" || true
dirs=("bench-results/$label-repeat")
if [ -n "$vtd" ]; then
  BENCH_JAR="$vtd" PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-repeat-vtd" 'B06Query\.B06QueryRepeat\.run' "$mode" -p row=VTD_XML || true
  dirs+=("bench-results/$label-repeat-vtd")
fi
PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-reported" 'B06Query\.B06(QueryOnly|Build|FirstResult)\.run' quick || true
for spec in "c03:C03-1M,C03-10M:1,2,3,4:NATIVE_STREAMING" "ord:ORD-1M,ORD-10M:5,6,7,8:NATIVE_STREAMING" \
            "c03-m2:C03-1M,C03-10M:2:M2_PROJECTION" "ord-m2:ORD-1M,ORD-10M:6,8:M2_PROJECTION"; do
  IFS=: read -r tag ds qs row <<< "$spec"
  PREFLIGHT_FIXTURES="C01-1K" tools/benchmark.sh "$label-streaming-$tag" 'B06Query\.B06Streaming\.run' quick \
    -p dataset="$ds" -p q="$qs" -p row="$row" || true
  dirs+=("bench-results/$label-streaming-$tag")
done
dirs+=("bench-results/$label-reported")
java -cp "$jar" io.github.xmlith.bench.P56Report p6 "bench-results/$label-summary.md" "${dirs[@]}" > /dev/null
grep -E '^\*\*(Geomean|P6)' "bench-results/$label-summary.md" || true
