#!/usr/bin/env bash
# Release gates that must hold at the exact release commit before any artifact is built for publication.
#   tools/release/release-gates.sh <version>        exit 1 with the list of failed gates
set -uo pipefail
cd "$(dirname "$0")/../.."
v=${1:?version}; bad=0
fail() { echo "GATE FAILED: $*"; bad=1; }
ok() { echo "ok: $*"; }
[[ "$v" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "version '$v' is not a plain release version"
pv=$(./mvnw -B -q -ntp help:evaluate -Dexpression=project.version -DforceStdout 2>/dev/null)
[ "$pv" = "$v" ] && ok "parent version $pv" || fail "parent version is '$pv', expected '$v'"
bv=$(./mvnw -B -q -ntp -f xmlith-bom/pom.xml help:evaluate -Dexpression=project.version -DforceStdout 2>/dev/null)
[ "$bv" = "$v" ] && ok "BOM version $bv" || fail "BOM version is '$bv', expected '$v'"
gid=$(./mvnw -B -q -ntp help:evaluate -Dexpression=project.groupId -DforceStdout 2>/dev/null)
[ "$gid" = io.github.xmlith ] && ok "groupId $gid" || fail "groupId is '$gid'"
snap=$(git grep -n -- '-SNAPSHOT' -- '*pom.xml' '*pom.canary.xml' ':(glob)*/src/main/**' | head -5)
[ -z "$snap" ] && ok "no SNAPSHOT references in POMs or production sources" || fail "SNAPSHOT references remain: $snap"
s=$( (sha256sum LICENSE 2>/dev/null || shasum -a 256 LICENSE) | cut -c1-64)
[ "$s" = cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30 ] && ok "LICENSE is the canonical Apache-2.0 text" \
  || fail "LICENSE differs from the canonical Apache-2.0 text"
grep -q 'owner confirmation pending' NOTICE && fail "NOTICE still has no confirmed copyright holder" || ok "NOTICE names the copyright holder"
grep -q 'CONDUCT CONTACT:' GOVERNANCE.md && fail "GOVERNANCE.md has no published conduct contact" || ok "conduct contact published"
for f in LICENSE NOTICE THIRD-PARTY-NOTICES.md; do [ -f "$f" ] && ok "$f present" || fail "$f missing"; done
tools/license-headers.sh check >/dev/null && ok "license headers" || fail "license headers missing (tools/license-headers.sh check)"
grep -q "^## \[$v\]" CHANGELOG.md && ok "CHANGELOG has a [$v] section" || fail "CHANGELOG.md has no '## [$v]' section"
[ "$bad" = 0 ] && echo "all release gates passed for $v" || exit 1
