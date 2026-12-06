#!/usr/bin/env bash
# Verifies the structure of a Central Portal bundle against tools/release/published-artifacts.txt:
# every intended artifact is present with POM, main jar, sources and javadoc jars (jar artifacts), signatures (.asc) and
# checksums (.md5, .sha1) for every file; nothing else (no internal module), correct groupId path and version, no
# SNAPSHOT, and no Hadoop class or artifact.
#   tools/release/verify-bundle.sh <central-bundle.zip> <version>
set -euo pipefail
cd "$(dirname "$0")/../.."
zip=${1:?bundle}; v=${2:?version}; bad=0
list=$(unzip -Z1 "$zip" | grep -v '/$')
fail() { echo "BUNDLE: $*"; bad=1; }
base=io/github/xmlith
while read -r a kind; do
  case "$a" in ''|'#'*) continue;; esac
  d="$base/$a/$v"
  files=("$d/$a-$v.pom")
  if [ "$kind" = jar ]; then files+=("$d/$a-$v.jar" "$d/$a-$v-sources.jar" "$d/$a-$v-javadoc.jar"); fi
  for f in "${files[@]}"; do
    for ext in "" .asc .md5 .sha1; do grep -qx "$f$ext" <<<"$list" || fail "missing $f$ext"; done
  done
done < tools/release/published-artifacts.txt
want=$(grep -vE '^(#|$)' tools/release/published-artifacts.txt | awk '{print $1}' | sort)
have=$(sed -nE "s#^$base/([^/]+)/.*#\1#p" <<<"$list" | sort -u)
extra=$(comm -13 <(echo "$want") <(echo "$have")); [ -z "$extra" ] || fail "unexpected artifacts: $extra"
other=$(grep -v "^$base/" <<<"$list" || true); [ -z "$other" ] || fail "files outside $base: $other"
grep -q -- '-SNAPSHOT' <<<"$list" && fail "SNAPSHOT file names in the bundle"
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
unzip -q "$zip" -d "$tmp"
grep -rl --include='*.pom' -e '-SNAPSHOT' "$tmp" && fail "SNAPSHOT references inside published POMs"
grep -qE -- '-tests\.jar$|-test-sources\.jar$' <<<"$list" && fail "test artifacts in the bundle: $(grep -E -- '-tests\.jar$' <<<"$list")"
for j in $(find "$tmp" -name '*.jar'); do
  unzip -Z1 "$j" | grep -qiE '(^|/)org/apache/hadoop/' && fail "Hadoop classes in $j"
done
python3 -I - "$tmp" <<'PY' || fail "Hadoop dependency declared in a published POM"
import glob, os, sys, xml.etree.ElementTree as ET
ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
bad = []
for p in glob.glob(os.path.join(sys.argv[1], '**', '*.pom'), recursive=True):
    for d in ET.parse(p).getroot().iter('{http://maven.apache.org/POM/4.0.0}dependency'):
        g = (d.findtext('m:groupId', '', ns) + ':' + d.findtext('m:artifactId', '', ns)).lower()
        if 'hadoop' in g:
            bad.append(p + ' ' + g)
print('\n'.join(bad)); sys.exit(1 if bad else 0)
PY
n=$(grep -c . <<<"$list")
[ "$bad" = 0 ] && echo "bundle ok: $(echo "$want" | wc -l | tr -d ' ') artifacts, $n files, version $v" || exit 1
