#!/usr/bin/env bash
# Downloads the W3C XML Conformance Test Suite 20130923 into testdata/external (git-ignored)
# and verifies the pinned SHA-256. License: W3C test suite license (see docs/reference/feature-matrix.md).
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://www.w3.org/XML/Test/xmlts20130923.tar.gz"
SHA="${W3C_SUITE_SHA256:-$(cat testdata/manifests/w3c-xmlts20130923.sha256 2>/dev/null || true)}"
dest=testdata/external
mkdir -p "$dest"
[ -f "$dest/xmlts20130923.tar.gz" ] || curl -fsSL -o "$dest/xmlts20130923.tar.gz" "$URL"
actual=$( (sha256sum "$dest/xmlts20130923.tar.gz" 2>/dev/null || shasum -a 256 "$dest/xmlts20130923.tar.gz") | awk '{print $1}')
if [ -n "$SHA" ] && [ "$actual" != "$SHA" ]; then echo "SHA-256 mismatch: $actual != $SHA" >&2; exit 1; fi
echo "sha256 $actual"
[ -d "$dest/xmlconf" ] || tar -xzf "$dest/xmlts20130923.tar.gz" -C "$dest"
echo "extracted to $dest/xmlconf"
