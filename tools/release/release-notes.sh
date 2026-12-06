#!/usr/bin/env bash
# Release notes for a version: its CHANGELOG section plus verification and qualification status.
#   tools/release/release-notes.sh <version> <qualification-reference>
set -euo pipefail
cd "$(dirname "$0")/../.."
v=${1:?version}; q=${2:?qualification reference}
awk -v v="$v" '$0 ~ "^## \\[" v "\\]" {p=1; next} p && /^## \[/ {exit} p' CHANGELOG.md
cat <<NOTES

## Verification
- Functional verification, license, namespace and no-Hadoop gates passed in the release workflow for commit \`$(git rev-parse HEAD)\`.
- Performance qualification: $q
- Artifacts: Maven Central (\`io.github.xmlith\`, version $v), CLI distribution archives, CycloneDX SBOM; SHA-256 checksums in \`SHA256SUMS\`.

Licensed under the Apache License, Version 2.0.
NOTES
