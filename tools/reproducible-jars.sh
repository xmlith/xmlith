#!/usr/bin/env bash
# Reproducible packaging check: two independent fresh clones of HEAD, `./mvnw -o -q package -DskipTests` in each (JDK of
# the environment; project.build.outputTimestamp pins entry times), then every library jar compared by SHA-256.
#   tools/reproducible-jars.sh <outfile>      (needs a populated ~/.m2: build online once on a new host)
set -euo pipefail
cd "$(dirname "$0")/.."
out=$1; head=$(git rev-parse --short HEAD)
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
for i in 1 2; do
  git clone -q "$PWD" "$work/c$i"
  (cd "$work/c$i" && ./mvnw -B -o -q package -DskipTests >/dev/null)
done
{
  echo "# library jars of $head: two independent fresh clones, ./mvnw -o -q package -DskipTests ($(java -version 2>&1 | head -1))"
  same=0; total=0
  while read -r j; do
    a=$(shasum -a 256 "$work/c1/$j" | cut -d' ' -f1); b=$(shasum -a 256 "$work/c2/$j" 2>/dev/null | cut -d' ' -f1 || true)
    total=$((total + 1)); if [ "$a" = "$b" ]; then same=$((same + 1)); echo "$j IDENTICAL $a"; else echo "$j DIFFERENT $a $b"; fi
  done < <(cd "$work/c1" && find . -path ./xmlith-benchmarks -prune -o -path '*/target/*.jar' -print | sed 's|^\./||' | grep -v -E 'benchmarks|sources|javadoc|tests\.jar' | sort)
  echo "identical: $same/$total"
} | tee "$out"
