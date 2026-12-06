#!/usr/bin/env bash
# Dependency isolation: the native modules' runtime graphs contain only Xmlith modules (JDK-only),
# and no module depends on an optional provider/adapter module it must not see. Prints one line per module; exit 1 on a
# violation. Needs the modules installed or packaged in the local repository (./mvnw -o install -DskipTests).
set -uo pipefail
cd "$(dirname "$0")/.."
native="xmlith-api xmlith-core xmlith-query xmlith-transform xmlith-validate xmlith-pipeline xmlith-binding xmlith-validate-binding xmlith-stax xmlith-sax xmlith-jaxp"
optional="xmlith-saxon xmlith-jaxb-jakarta xmlith-arrow xmlith-parquet xmlith-jdbc"
fail=0
dir=$PWD/target/dependency-isolation; mkdir -p "$dir"
for m in $native $optional xmlith-cli; do
  ./mvnw -B -o -q dependency:list -pl "$m" -DincludeScope=runtime -DoutputFile="$dir/$m.txt" -DexcludeTransitive=false >/dev/null 2>&1 \
    || { echo "$m: dependency:list failed"; fail=1; continue; }
  [ -s "$dir/$m.txt" ] || { echo "$m: FAIL no dependency list produced (fail closed)"; fail=1; continue; }
  grep -q "The following files have been resolved" "$dir/$m.txt" || { echo "$m: FAIL unexpected dependency list"; fail=1; continue; }
  deps=$(grep -E '^\s+[^ ]+:[^ ]+:jar:' "$dir/$m.txt" | sed 's/^ *//' | cut -d: -f1,2 | sort -u)
  third=$(echo "$deps" | grep -v '^io\.github\.xmlith:' | grep -v '^$' | tr '\n' ' ')
  opt=$(echo "$deps" | grep -E "^io\.github\.xmlith:($(echo $optional | tr ' ' '|'))$" | tr '\n' ' ')
  case " $native " in
    *" $m "*) [ -z "$third" ] && [ -z "$opt" ] && echo "$m: OK (Xmlith modules only)" || { echo "$m: VIOLATION third-party=[$third] optional=[$opt]"; fail=1; } ;;
    *) if [ "$m" = xmlith-cli ] && [ -n "$opt" ]; then echo "$m: VIOLATION optional modules [$opt]"; fail=1; else echo "$m: third-party=[${third:-none}]"; fi ;;
  esac
  echo "$deps" | grep -qi hadoop && { echo "$m: VIOLATION hadoop"; fail=1; }
done
exit $fail
