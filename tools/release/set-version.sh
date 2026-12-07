#!/usr/bin/env bash
# Changes the project version everywhere it is part of the build or of a runtime identity:
# every tracked pom.xml (including xmlith-bom and the no-Hadoop canary projects) and the engine identities of
# QueryPlan and TransformPlan (part of plan cache keys and batch run identities). Documentation keeps its own wording
# (planned release coordinates versus local SNAPSHOT builds) and is updated by hand.
#   tools/release/set-version.sh <from> <to>        e.g. tools/release/set-version.sh 0.9.0-SNAPSHOT 0.9.0
set -euo pipefail
cd "$(dirname "$0")/../.."
from=${1:?from}; to=${2:?to}
[ "$from" != "$to" ] || { echo "same version"; exit 2; }
files=$(git grep -lF -- "<version>$from</version>" -- '*pom.xml' '*pom.canary.xml')
files="$files
xmlith-query/src/main/java/io/github/xmlith/query/QueryPlan.java
xmlith-transform/src/main/java/io/github/xmlith/transform/TransformPlan.java"
n=0
while IFS= read -r f; do
  [ -n "$f" ] || continue
  FROM="$from" TO="$to" perl -pi -e 's/\Q$ENV{FROM}\E/$ENV{TO}/g' "$f"; n=$((n + 1))
done <<<"$files"
left=$(git grep -lF -- "$from" -- '*pom.xml' '*pom.canary.xml' ':(glob)xmlith-*/src/main/**' || true)
echo "updated $n files from $from to $to"
[ -z "$left" ] || { echo "still referencing $from:"; echo "$left"; exit 1; }
echo "next: ./mvnw -B verify, regenerate the candidate manifest, update CHANGELOG.md and the documentation coordinates"
