#!/usr/bin/env bash
# Production-source checksum manifest of the frozen candidate.
#   tools/production-manifest.sh write [<rev>=CANDIDATE] <out-file>   (rev required when CANDIDATE is empty)
#       SHA-256 of every candidate-tree file at <rev> (committed content via `git archive`, not the working tree),
#       one "<sha256>  <path>" line per file, sorted by path. The candidate tree is every tracked file except
#       NON_CANDIDATE_RE (tools/candidate.env).
#   tools/production-manifest.sh verify <manifest>
#       Verifies the current directory (a git checkout or an unpacked package): every listed file present with equal
#       SHA-256, and no candidate-tree file that the manifest does not list (git: tracked files; otherwise all files,
#       ignoring target/ and .git/). In a git checkout the committed content at HEAD is hashed and any uncommitted
#       candidate-tree modification fails (MODIFIED); in an unpacked package the files themselves are hashed.
#       Exit 0 only when identical; prints MISSING / CHANGED / EXTRA / MODIFIED lines otherwise.
set -euo pipefail
cd "$(dirname "$0")/.."
. tools/candidate.env
sha() { if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }
case "${1:?usage: write [<rev>] <out> | verify <manifest>}" in
  write)
    if [ $# -eq 3 ]; then rev=$2; outf=$3; else rev=${CANDIDATE:?"CANDIDATE is empty: give the revision explicitly"}; outf=${2:?out-file}; fi
    tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
    git ls-tree -r --name-only "$rev" | grep -v -E "$NON_CANDIDATE_RE" | LC_ALL=C sort > "$tmp/list"
    git archive --format=tar "$rev" | tar -x -C "$tmp" -f - $(cat "$tmp/list")
    (cd "$tmp" && while IFS= read -r f; do sha "$f"; done < list) | sed 's/ \*/  /' > "$outf"
    echo "$(wc -l < "$outf" | tr -d ' ') files at $(git rev-parse "$rev") -> $outf (manifest sha256 $(sha "$outf" | cut -c1-64))"
    ;;
  verify)
    shown=${2:?manifest}; m=$(cd "$(dirname "$shown")" && pwd)/$(basename "$shown")
    tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
    cut -c67- "$m" | LC_ALL=C sort > "$tmp/want"
    if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
      echo yes > "$tmp/git"
      git ls-files | grep -v -E "$NON_CANDIDATE_RE" | LC_ALL=C sort > "$tmp/have"
    else
      find . -type f -not -path './.git/*' -not -path '*/target/*' | sed 's|^\./||' | grep -v -E "$NON_CANDIDATE_RE" \
        | grep -v -E '^xmlith-benchmarks-vtd/' | LC_ALL=C sort > "$tmp/have"
    fi
    bad=0
    while IFS= read -r f; do echo "MISSING $f"; bad=1; done < <(LC_ALL=C comm -23 "$tmp/want" "$tmp/have")
    while IFS= read -r f; do echo "EXTRA $f"; bad=1; done < <(LC_ALL=C comm -13 "$tmp/want" "$tmp/have")
    if [ -s "$tmp/git" ]; then
      # git checkout: hash the committed content at HEAD as checked out (`cat-file --filters`, the same conversion as
      # `git archive`) and require git to report no candidate-tree modification.
      while IFS= read -r l; do echo "MODIFIED ${l:3}"; bad=1; done < <(git status --porcelain --untracked-files=no | grep -v -E "^.. ${NON_CANDIDATE_RE#^}" || true)
      while read -r want f; do
        git cat-file -e "HEAD:$f" 2>/dev/null || continue
        got=$(git cat-file --filters "HEAD:$f" | sha | cut -c1-64); [ "$got" = "$want" ] || { echo "CHANGED $f"; bad=1; }
      done < "$m"
    else
      while read -r want f; do
        [ -f "$f" ] || continue
        got=$(sha "$f" | cut -c1-64); [ "$got" = "$want" ] || { echo "CHANGED $f"; bad=1; }
      done < "$m"
    fi
    n=$(wc -l < "$m" | tr -d ' ')
    if [ $bad -eq 0 ]; then echo "IDENTICAL: $n candidate-tree files match $shown"; else echo "NOT IDENTICAL to $shown" >&2; exit 1; fi
    ;;
  *) echo "usage: write [<rev>] <out> | verify <manifest>" >&2; exit 2 ;;
esac
