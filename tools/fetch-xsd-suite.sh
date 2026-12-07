#!/usr/bin/env bash
# Downloads the W3C XML Schema Test Suite (XSTS 2007-06-20, xmlschema2006-11-06) into testdata/external/xsts
# (git-ignored) and verifies the pinned SHA-256. Needed by W3cXsdSuiteTest (skipped otherwise). License: W3C test
# suite licenses (see 00COPYRIGHT in the archive).
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://www.w3.org/XML/2004/xml-schema-test-suite/xmlschema2006-11-06/xsts-2007-06-20.tar.gz"
SHA="$(cat testdata/manifests/w3c-xsts-2007-06-20.sha256)"
dest=testdata/external/xsts
mkdir -p "$dest"
[ -f "$dest/xsts-2007-06-20.tar.gz" ] || curl -fsSL -o "$dest/xsts-2007-06-20.tar.gz" "$URL"
actual=$( (sha256sum "$dest/xsts-2007-06-20.tar.gz" 2>/dev/null || shasum -a 256 "$dest/xsts-2007-06-20.tar.gz") | awk '{print $1}')
if [ "$actual" != "$SHA" ]; then echo "SHA-256 mismatch: $actual != $SHA" >&2; exit 1; fi
echo "sha256 $actual"
[ -d "$dest/xmlschema2006-11-06" ] || tar -xzf "$dest/xsts-2007-06-20.tar.gz" -C "$dest"
echo "extracted to $dest/xmlschema2006-11-06"
