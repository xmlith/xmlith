#!/usr/bin/env bash
# Writes the provenance of a P10 campaign as "key: value" lines (read by io.github.xmlith.bench.P10Qualification).
#   tools/p10-provenance.sh <protocol> <campaign> <driver> <label> <iterations> <rows> <jar> <fixture> <fixture-name> <jvm-flags...>
# Called by tools/p10.sh and tools/p10s.sh before the run starts (the tree state is taken before any output is written).
set -uo pipefail
cd "$(dirname "$0")/.."
. tools/candidate.env
sha() { if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }
protocol=$1 campaign=$2 driver=$3 label=$4 iters=$5 rows=$6 jar=$7 fx=$8 fxname=$9; shift 9
kv() { printf '%s: %s\n' "$1" "$2"; }
kv protocol "$protocol"
kv campaign "$campaign"
kv driver "$driver"
kv label "$label"
kv iterations "$iters"
kv rows "$rows"
kv date "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  kv git_commit "$(git rev-parse HEAD)"
  kv git_dirty_files "$(git status --porcelain -- . ':(exclude)bench-results' | wc -l | tr -d ' ')"  # campaign outputs excluded
  if [ -n "$CANDIDATE" ] && git cat-file -e "$CANDIDATE^{commit}" 2>/dev/null; then
    extra=$(git diff --name-only "$CANDIDATE" HEAD 2>/dev/null | grep -v -E "$NON_CANDIDATE_RE" | wc -l | tr -d ' ')
    kv production_equal_candidate "$([ "$extra" = 0 ] && echo yes || echo "no ($extra candidate-tree files differ)")"
  elif [ -f "$CANDIDATE_MANIFEST" ]; then
    r=$(tools/production-manifest.sh verify "$CANDIDATE_MANIFEST" 2>&1 | tail -1)
    kv production_equal_candidate "$(echo "$r" | grep -q '^IDENTICAL' && echo yes || echo "no (manifest: $r)")"
  else
    kv production_equal_candidate "unknown (no candidate commit or manifest in this repository)"
  fi
else
  kv git_commit "unknown (no git checkout)"; kv git_dirty_files "unknown"; kv production_equal_candidate "unknown (no git checkout)"
fi
kv production_candidate "${CANDIDATE:-manifest:$(sha "$CANDIDATE_MANIFEST" 2>/dev/null | cut -c1-64)}"
kv jar_sha256 "$(sha "$jar" | cut -c1-64)"
kv fixture "$fxname"
kv fixture_sha256 "$(sha "$fx" | cut -c1-64)"
kv fixture_expected_sha256 "$(grep "  $fxname\$" testdata/manifests/c10-v1.sha256 | cut -c1-64)"
kv java "$(java -version 2>&1 | head -1)"
kv java_runtime "$(java -version 2>&1 | sed -n 2p)"
kv jvm_flags "$(printf '%s ' "$@" | sed -E 's/(password=)[^ ]*/\1<redacted>/')"
