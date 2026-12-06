#!/usr/bin/env bash
# Qualification: 1 GiB streaming extraction with external peak RSS (Portable time parsing).
#   tools/extract.sh <label> [bytes=1073741824] [runs=3] [engines...=NATIVE WOODSTOX]
# The document is generated deterministically (C03 shape, seed 304) under testdata/generated/scale/ (never committed).
set -euo pipefail
cd "$(dirname "$0")/.."
label="$1"; bytes="${2:-1073741824}"; runs="${3:-3}"; shift $(( $# >= 3 ? 3 : $# ))
engines=("$@"); [ ${#engines[@]} -eq 0 ] && engines=(NATIVE WOODSTOX)
out="bench-results/$label"; [ -e "$out" ] && { echo "refusing to overwrite $out" >&2; exit 2; }
mkdir -p "$out"
file="testdata/generated/scale/C03-$bytes.xml"
jar=xmlith-benchmarks/target/benchmarks.jar
{ git rev-parse HEAD; git status --porcelain | head -5; java -version 2>&1 | head -1; tools/host-info.sh; } > "$out/provenance.txt"
for e in "${engines[@]}"; do
    if [ "$(uname)" = Darwin ]; then
        /usr/bin/time -l java -Xms256m -Xmx256m -XX:+UseParallelGC -cp "$jar" io.github.xmlith.bench.ExtractionRun "$e" "$file" "$bytes" "$runs" \
            > "$out/$e.csv" 2> "$out/$e.time"
        rss=$(awk '/maximum resident set size/ {print $1}' "$out/$e.time")
    else
        /usr/bin/time -v java -Xms256m -Xmx256m -XX:+UseParallelGC -cp "$jar" io.github.xmlith.bench.ExtractionRun "$e" "$file" "$bytes" "$runs" \
            > "$out/$e.csv" 2> "$out/$e.time"
        rss=$(( $(awk -F: '/Maximum resident set size/ {gsub(/ /,"",$2); print $2}' "$out/$e.time") * 1024 ))
    fi
    echo "rss,$e,peakRssBytes=$rss" >> "$out/$e.csv"
done
cat "$out"/*.csv
