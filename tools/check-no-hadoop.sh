#!/usr/bin/env bash
# Prove the absence of Hadoop in every resolved classpath (all modules, test scope, all build profiles) and
# in the packaged artifacts. Run after `./mvnw -B install -DskipTests` (plus -Pgpl-bench where the local comparator harness exists) (packaged jars must exist).
# Output: target/no-hadoop/{classpath-jars.txt,scan.txt}. Exit non-zero on any finding.
set -euo pipefail
cd "$(dirname "$0")/.."
# the isolated GPL comparator harness is local-only: include its profile only where it is present
GPL=(); [ -f xmlith-benchmarks-vtd/pom.xml ] && GPL=(-Pgpl-bench)
out=target/no-hadoop; mkdir -p "$out"
./mvnw -B -q -o dependency:list ${GPL[@]+"${GPL[@]}"} -DincludeScope=test -DoutputAbsoluteArtifactFilename=true -DexcludeTransitive=false \
  -DoutputFile=target/dependency-list.txt -DappendOutput=false >"$out/mvn.log" 2>&1 || { tail -20 "$out/mvn.log"; exit 2; }
# enforcer rule over the same graph (validate phase, every module and profile)
./mvnw -B -q -o validate ${GPL[@]+"${GPL[@]}"} >>"$out/mvn.log" 2>&1 || { echo "enforce-no-hadoop FAILED"; tail -20 "$out/mvn.log"; exit 1; }
cat */target/dependency-list.txt | grep -oE '(/[^ :]+\.jar)' | sort -u >"$out/classpath-jars.txt"
ls */target/*.jar 2>/dev/null | grep -v -- '-sources.jar' >>"$out/classpath-jars.txt" || true
python3 -I tools/no_hadoop_scan.py tools/no-hadoop-allowlist.txt "@$out/classpath-jars.txt" | tee "$out/scan.txt"
