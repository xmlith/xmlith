#!/usr/bin/env bash
# JPMS and class-path interoperability: compiles one application against the packaged library jars twice - as a
# named module (module-info, library jars as automatic modules on --module-path) and on the plain class path - runs
# both and requires identical functional output. Prerequisite: ./mvnw -B -o package -DskipTests.
#   tools/jpms-check.sh <outdir>
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out=${1:?output directory}; mkdir -p "$out"; out=$(cd "$out" && pwd)
mods="xmlith-api xmlith-core xmlith-query xmlith-transform xmlith-validate xmlith-pipeline xmlith-binding xmlith-stax xmlith-sax xmlith-jaxp xmlith-saxon"
jars=()
for m in $mods; do
  j=$(ls "$root/$m"/target/"$m"-*.jar | grep -Ev -- '-(tests|sources|javadoc)\.jar$' | head -1)
  name=$(unzip -p "$j" META-INF/MANIFEST.MF | tr -d '\r' | sed -n 's/^Automatic-Module-Name: //p')
  [ -n "$name" ] || { echo "FAIL: $m has no Automatic-Module-Name"; exit 1; }
  echo "$m -> $name" >> "$out/modules.txt"
  jars+=("$j")
done
# third-party runtime jars of the optional provider module (Saxon HE + xmlresolver), from the local repository
(cd "$root" && ./mvnw -B -o -q dependency:build-classpath -pl xmlith-saxon -Dmdep.includeScope=runtime -Dmdep.outputFile="$out/saxon-cp.txt") >/dev/null
for j in $(tr ':' ' ' < "$out/saxon-cp.txt"); do case "$j" in */io/github/xmlith/*) ;; *) jars+=("$j"); echo "third-party $(basename "$j")" >> "$out/modules.txt";; esac; done
mp=$(IFS=:; echo "${jars[*]}")
src=$root/tools/jpms-check/src/io.github.xmlith.jpmscheck
rm -rf "$out/mod" "$out/cp"
javac --release 21 --module-path "$mp" -d "$out/mod" $(find "$src" -name '*.java') > "$out/javac-module.log" 2>&1
java --module-path "$mp:$out/mod" -m io.github.xmlith.jpmscheck/io.github.xmlith.jpmscheck.Main > "$out/run-module.txt" 2>&1
javac --release 21 -cp "$mp" -d "$out/cp" "$src/io/github/xmlith/jpmscheck/Main.java" > "$out/javac-classpath.log" 2>&1
java -cp "$mp:$out/cp" io.github.xmlith.jpmscheck.Main > "$out/run-classpath.txt" 2>&1
a=$(grep -E 'cursorEvents|providers' "$out/run-module.txt"); b=$(grep -E 'cursorEvents|providers' "$out/run-classpath.txt")
cat "$out/run-module.txt" "$out/run-classpath.txt"
grep -q 'namedModule=true coreModule=io.github.xmlith.core' "$out/run-module.txt" || { echo "FAIL: not run as a named module"; exit 1; }
grep -q 'namedModule=false' "$out/run-classpath.txt" || { echo "FAIL: class-path run"; exit 1; }
[ "$a" = "$b" ] && echo "JPMS-CHECK PASS (module path = class path)" || { echo "FAIL: outputs differ"; exit 1; }
