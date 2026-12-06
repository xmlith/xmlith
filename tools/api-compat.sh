#!/usr/bin/env bash
# API compatibility report: source and binary compatibility of every module jar against a baseline ref.
#   tools/api-compat.sh <baseline-ref> <outdir>        e.g. tools/api-compat.sh v0.9.0 target/api-compat
# The baseline is built with `package` in a temporary detached worktree (never `install`); the current tree must be
# packaged already (./mvnw -B -o package -DskipTests). japicmp is pinned and report-only (a build tool, never a runtime
# dependency). Internal packages (io.github.xmlith.*.internal) are excluded: they are not public API.
set -euo pipefail
base=${1:?baseline ref}
out=${2:?output directory}
V=0.23.1
root=$(git rev-parse --show-toplevel)
jar=$HOME/.m2/repository/com/github/siom79/japicmp/japicmp/$V/japicmp-$V-jar-with-dependencies.jar
[ -f "$jar" ] || (cd "$root" && ./mvnw -B -q dependency:get -Dartifact=com.github.siom79.japicmp:japicmp:$V:jar:jar-with-dependencies)
mkdir -p "$out"
out=$(cd "$out" && pwd)
tmp=$(mktemp -d)
wt=$tmp/base
git -C "$root" worktree add --detach -q "$wt" "$base"
cleanup() { git -C "$root" worktree remove --force "$wt" >/dev/null 2>&1 || true; rm -rf "$tmp"; }
trap cleanup EXIT
(cd "$wt" && ./mvnw -B -q -o package -DskipTests > "$out/baseline-build.log" 2>&1) || { echo "baseline build failed: $out/baseline-build.log"; exit 1; }
summary=$out/summary.md
{
  echo "# API compatibility vs $base ($(git -C "$root" rev-parse --short "$base")) — current $(git -C "$root" rev-parse --short HEAD)$(git -C "$root" diff --quiet || echo '+dirty')"
  echo
  echo "japicmp $V, access ≥ protected, \`io.github.xmlith.*.internal\` excluded, missing classes ignored (report-only)."
  echo
  echo "| Module | Status | Modified/new/removed public classes | Binary incompatible | Source incompatible |"
  echo "|---|---|---|---|---|"
} > "$summary"
for pom in "$root"/*/pom.xml; do
  m=$(basename "$(dirname "$pom")")
  git -C "$root" ls-files --error-unmatch "$m/pom.xml" >/dev/null 2>&1 || continue   # local-only (gitignored) modules
  new=$(ls "$root/$m"/target/"$m"-*.jar 2>/dev/null | grep -Ev -- '-(tests|sources|javadoc|shaded)\.jar$' | head -1 || true)
  [ -n "$new" ] || continue
  old=$(ls "$wt/$m"/target/"$m"-*.jar 2>/dev/null | grep -Ev -- '-(tests|sources|javadoc|shaded)\.jar$' | head -1 || true)
  if [ -z "$old" ]; then
    echo "| $m | NEW (no baseline) | — | — | — |" >> "$summary"
    continue
  fi
  java -jar "$jar" -o "$old" -n "$new" -a protected -m --ignore-missing-classes -e 'io.github.xmlith.*.internal.*' \
    --markdown > "$out/$m.md" 2>"$out/$m.err" || true
  # verdicts from japicmp itself (its markdown lists every change with its compatibility kind)
  bin=0; src=0
  java -jar "$jar" -o "$old" -n "$new" -a protected --ignore-missing-classes -e 'io.github.xmlith.*.internal.*' \
    --error-on-binary-incompatibility >/dev/null 2>>"$out/$m.err" || bin=1
  java -jar "$jar" -o "$old" -n "$new" -a protected --ignore-missing-classes -e 'io.github.xmlith.*.internal.*' \
    --error-on-source-incompatibility >/dev/null 2>>"$out/$m.err" || src=1
  mod=$(grep -cE '^\| (Modified|New|Removed) +\| \[' "$out/$m.md" || true)
  if [ "$bin" = 0 ] && [ "$src" = 0 ]; then
    st=$([ "$mod" = 0 ] && echo unchanged || echo "compatible changes")
  else
    st=INCOMPATIBLE
  fi
  yn() { [ "$1" = 1 ] && echo "**yes**" || echo no; }
  echo "| $m | $st | $mod | $(yn $bin) | $(yn $src) |" >> "$summary"
done
cat "$summary"
