#!/usr/bin/env bash
# Prove the absence of Hadoop in every resolved classpath (all modules, test scope, all build profiles) and
# in the packaged artifacts. Run after `./mvnw -B install -DskipTests` (packaged jars must exist). Where the local-only
# comparator harness xmlith-benchmarks-vtd/ exists (never in the public repository), it is checked as well.
# Output: target/no-hadoop/{classpath-jars.txt,scan.txt}. Exit non-zero on any finding.
set -euo pipefail
cd "$(dirname "$0")/.."
# the isolated GPL comparator harness is local-only and outside the reactor: checked with -f where present
HARNESS=xmlith-benchmarks-vtd/pom.xml
out=target/no-hadoop; mkdir -p "$out"
./mvnw -B -q -o dependency:list -DincludeScope=test -DoutputAbsoluteArtifactFilename=true -DexcludeTransitive=false \
  -DoutputFile=target/dependency-list.txt -DappendOutput=false >"$out/mvn.log" 2>&1 || { tail -20 "$out/mvn.log"; exit 2; }
# enforcer rule over the same graph (validate phase, every module and profile)
./mvnw -B -q -o validate >>"$out/mvn.log" 2>&1 || { echo "enforce-no-hadoop FAILED"; tail -20 "$out/mvn.log"; exit 1; }
if [ -f "$HARNESS" ]; then
  ./mvnw -B -q -o -f "$HARNESS" dependency:list -DincludeScope=test -DoutputAbsoluteArtifactFilename=true \
    -DexcludeTransitive=false -DoutputFile=target/dependency-list.txt -DappendOutput=false >>"$out/mvn.log" 2>&1 \
    || { tail -20 "$out/mvn.log"; exit 2; }
  ./mvnw -B -q -o -f "$HARNESS" validate >>"$out/mvn.log" 2>&1 || { echo "enforce-no-hadoop FAILED (harness)"; tail -20 "$out/mvn.log"; exit 1; }
fi
cat */target/dependency-list.txt | grep -oE '(/[^ :]+\.jar)' | sort -u >"$out/classpath-jars.txt"
ls */target/*.jar 2>/dev/null | grep -v -- '-sources.jar' >>"$out/classpath-jars.txt" || true
python3 -I tools/no_hadoop_scan.py tools/no-hadoop-allowlist.txt "@$out/classpath-jars.txt" | tee "$out/scan.txt"
