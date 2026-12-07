#!/usr/bin/env bash
# Gate self-test: a deliberately introduced prohibited dependency must fail the build (direct, transitive,
# forked artifactId, Hadoop-requiring library), and the archive scanner must reject shaded Hadoop classes while
# accepting Parquet-format names. Output: target/no-hadoop/gate-selftest.txt.
set -euo pipefail
cd "$(dirname "$0")/.."
out=target/no-hadoop; mkdir -p "$out"; log="$out/canary.log"; res="$out/gate-selftest.txt"; : >"$res"
fail() { echo "GATE SELF-TEST FAILED: $*" | tee -a "$res"; exit 1; }
# The canary projects are stored as pom.canary.xml so that dependency scanners (GitHub dependency graph, Dependabot)
# never treat their deliberately banned coordinates as real dependencies; they are materialized at the same depth.
canary=target/no-hadoop-canary; rm -rf "$canary"; mkdir -p "$canary"
(cd tools/no-hadoop-canary && find . -name pom.canary.xml) | while IFS= read -r f; do
  mkdir -p "$canary/$(dirname "$f")"; cp "tools/no-hadoop-canary/$f" "$canary/$(dirname "$f")/pom.xml"
done
if ./mvnw -B -o -f "$canary/pom.xml" validate -fae >"$log" 2>&1; then fail "the canary build passed"; fi
grep -q 'canary-direct .* FAILURE' "$log" || fail "direct module not rejected"
grep -q 'canary-transitive .* FAILURE' "$log" || fail "transitive module not rejected"
for c in 'org.apache.hadoop:hadoop-common:pom:0.0.0-xmlith-canary <--- banned' \
         'org.example.fork:hadoop-client-api-relocated:pom:0.0.0-xmlith-canary <--- banned' \
         'org.apache.parquet:parquet-hadoop:pom:0.0.0-xmlith-canary <--- banned'; do
  grep -qF "$c" "$log" || fail "not banned: $c"; echo "rejected: ${c%% <---*}" >>"$res"
done
grep -A1 'innocent-wrapper:pom:1.0.0' "$log" | grep -q 'hadoop-common.*banned' || fail "transitive path not reported"
echo "rejected transitively: org.example.canary:innocent-wrapper -> org.apache.hadoop:hadoop-common" >>"$res"
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
python3 -I - "$tmp" <<'PY'
import sys, zipfile, os
d = sys.argv[1]
def jar(name, entries):
    with zipfile.ZipFile(os.path.join(d, name), 'w') as z:
        for e in entries: z.writestr(e, b'\xca\xfe\xba\xbe')
jar('shaded.jar', ['com/acme/shaded/org/apache/hadoop/conf/Configuration.class'])
jar('shim.jar', ['com/acme/compat/HadoopInputFileShim.class'])
jar('clean.jar', ['org/apache/parquet/format/RowGroup.class', 'dev/hardwood/codec/GzipCodec.class', 'io/github/xmlith/x/Snappy.class'])
with zipfile.ZipFile(os.path.join(d, 'fat.jar'), 'w') as z:
    z.write(os.path.join(d, 'shaded.jar'), 'BOOT-INF/lib/shaded.jar')
PY
for j in shaded shim fat; do
  if python3 -I tools/no_hadoop_scan.py tools/no-hadoop-allowlist.txt "$tmp/$j.jar" >>"$res" 2>&1; then fail "scanner accepted $j.jar"; fi
  echo "scanner rejected $j.jar" >>"$res"
done
python3 -I tools/no_hadoop_scan.py tools/no-hadoop-allowlist.txt "$tmp/clean.jar" >>"$res" 2>&1 || fail "scanner rejected the clean jar"
echo "scanner accepted clean.jar (Parquet format names)" >>"$res"
echo "GATE SELF-TEST PASSED" | tee -a "$res"
