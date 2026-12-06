#!/usr/bin/env bash
# Guards the io.github.xmlith / xmlith-* rename: fails when a legacy package name, module or artifact name, or
# runtime identifier reappears in code, build files, tooling, workflows or user documentation. The persisted format
# identifiers that deliberately keeps (xmlengine-checkpoint, xmlengine-batches, xmlengine-canonical-id,
# .xmlengine.lock) are allowed. Engineering records outside the public documentation and the verbatim published
# measurement records (docs/performance/evidence/) are not checked.
set -uo pipefail
cd "$(dirname "$0")/../.."
mods='bom|api|testkit|core|stax|sax|binding|jaxb-jakarta|schema-codegen|validate|query|jaxp|saxon|transform|pipeline|arrow|parquet|jdbc|simd|cli|examples|conformance|benchmarks'
paths=(':(glob)xmlith-*/**' ':(glob)tools/**' ':(glob).github/**' 'pom.xml' 'README.md' 'CONTRIBUTING.md' ':(glob)public-docs/**')
[ -d public-docs ] || paths+=(':(glob)docs/**')
hits=$(git grep -nIE "org[./]xmlengine|xml-engine|XMLENGINE_|xmlengine[.:-]|(^|[^A-Za-z0-9_-]|[^A-Za-z0-9_]-)xml-($mods)([^A-Za-z0-9]|$)" -- "${paths[@]}" \
  ':!tools/release/check-legacy-names.sh' ':!tools/internal/**' ':!docs/performance/evidence/**' \
  | grep -vE 'xmlengine-checkpoint|xmlengine-batches|xmlengine-canonical-id|\.xmlengine\.lock' || true)
# escaped and partially renamed forms (e.g. a regex 'org\.xmlengine' or a half-renamed 'org.xmlith')
hits2=$(git grep -nIF -e 'org\.xml' -e 'org.xmlith' -e 'org/xmlith' -e 'xml\-' -- "${paths[@]}" \
  ':!tools/release/check-legacy-names.sh' ':!tools/internal/**' ':!docs/performance/evidence/**' || true)
hits="$hits${hits2:+$'\n'$hits2}"
if [ -n "$hits" ]; then echo "$hits"; echo "legacy names found"; exit 1; fi
echo "legacy names: none"
