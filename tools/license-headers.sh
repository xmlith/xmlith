#!/usr/bin/env bash
# Apache-2.0 source headers for Java files.
#   tools/license-headers.sh check   exit 1 and list files without the header
#   tools/license-headers.sh apply   prepend the header to files without it (idempotent)
#   optional further arguments: git pathspecs that restrict the files (e.g. ':!xmlith-examples/src/main/java/io/github/xmlith/examples/docs')
# Scope: every tracked or new *.java under */src/main/java, */src/test/java and tools/jpms-check/src (test resources and
# generated sources are not touched). Copyright ownership is stated once, in NOTICE.
set -euo pipefail
cd "$(dirname "$0")/.."
mode=${1:?check|apply}; shift
read -r -d '' HEADER <<'H' || true
/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * See the NOTICE file distributed with this work for copyright ownership.
 */
H
missing=0
while IFS= read -r f; do
  [ -f "$f" ] || continue
  if head -3 "$f" | grep -q 'SPDX-License-Identifier: Apache-2.0'; then continue; fi
  if [ "$mode" = apply ]; then
    { printf '%s\n' "$HEADER"; cat "$f"; } > "$f.hdr" && mv "$f.hdr" "$f"
  else
    echo "missing header: $f"; missing=$((missing + 1))
  fi
done < <(git ls-files -co --exclude-standard -- ':(glob)*/src/main/java/**/*.java' ':(glob)*/src/test/java/**/*.java' ':(glob)tools/jpms-check/src/**/*.java' "$@" | sort -u)
[ "$mode" = check ] && { echo "license headers: $missing file(s) missing"; [ "$missing" -eq 0 ]; } || true
