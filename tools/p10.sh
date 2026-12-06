#!/usr/bin/env bash
# P10 adapter driver: tools/p10.sh <label> <100K|1M> <ROW:BASELINE>... [iterations=10]
#   PROTOCOL=P10-v2 (default): the prospective P10-v2 (docs/performance/methodology.md) - A1/A1B, Q1/Q1B,
#     Q2/Q2B are mandatory rows (>= 0.90, P10-v1 definitions); J1/J1B is the historical P10-v1 row, informational under
#     P10-v2. Output bench-results/p10-v2/<label>/. The measurement class (SCREENING or FORMAL) and the verdict are decided
#     only by io.github.xmlith.bench.P10Qualification from provenance.txt and the host-start/during/end evidence.
#   PROTOCOL=P10-v1: the historical P10-v1 protocol (docs/performance/methodology.md); output <label>/
#     with its original summary text.
# For every iteration the row order is rotated and each row runs in a fresh JVM (3 warm-up + 1 measured). Fixtures are
# generated (TypedFeedGenerator v1) into target/p10 and checked against testdata/manifests/c10-v1.sha256.
# Env: HOST_SAMPLE_SECONDS (default 5).
set -euo pipefail
cd "$(dirname "$0")/.."
label=$1; size=$2; shift 2
iters=10; pairs=()
for a in "$@"; do if [[ "$a" =~ ^[0-9]+$ ]]; then iters=$a; else pairs+=("$a"); fi; done
protocol=${PROTOCOL:-P10-v2}
case "$protocol" in
  P10-v2) out=bench-results/p10-v2/$label; mode=P10-v2 ;;
  P10-v1) out=bench-results/m7-p10/$label; mode=P10-v1 ;;
  *) echo "PROTOCOL must be P10-v2 or P10-v1 (P10S-v2: tools/p10s.sh)" >&2; exit 2 ;;
esac
[ -e "$out" ] && { echo "refusing to overwrite $out" >&2; exit 2; }
jar=xmlith-benchmarks/target/benchmarks.jar; [ -f "$jar" ] || { echo "build xmlith-benchmarks first" >&2; exit 2; }
n=$([ "$size" = 1M ] && echo 1000000 || echo 100000); fx=target/p10/c10-$size.xml; mkdir -p target/p10
want=$(grep "  C10-$size\$" testdata/manifests/c10-v1.sha256 | cut -c1-64)
if [ ! -f "$fx" ] || [ "$(shasum -a 256 "$fx" | cut -c1-64)" != "$want" ]; then
  # fixture-generator classpath (not produced by the build, needs the modules installed: runbook)
  [ -f xmlith-pipeline/target/cp.txt ] || ./mvnw -B -q -o dependency:build-classpath -pl xmlith-pipeline \
    -Dmdep.outputFile="$PWD/xmlith-pipeline/target/cp.txt" >/dev/null
  cp="xmlith-pipeline/target/test-classes:xmlith-pipeline/target/classes:$(cat xmlith-pipeline/target/cp.txt)"
  java -cp "$cp" io.github.xmlith.pipeline.typed.TypedFeedGenerator "$fx" "$n" >/dev/null
  [ "$(shasum -a 256 "$fx" | cut -c1-64)" = "$want" ] || { echo "fixture checksum mismatch" >&2; exit 1; }
fi
rows=(); for p in "${pairs[@]}"; do rows+=("${p%%:*}" "${p##*:}"); done
flags=(-Xmx2g --add-opens=java.base/java.nio=org.apache.arrow.memory.core,ALL-UNNAMED)
jflags=(); for r in "${rows[@]}"; do [[ $r == J* ]] && \
  jflags=(-Dxmlith.p10.jdbc=jdbc:postgresql://127.0.0.1:55432/xmlith -Dxmlith.p10.user=xmlith -Dxmlith.p10.password=xmlith); done
prov=$(tools/p10-provenance.sh "$protocol" "adapters-$size" tools/p10.sh "$label" "$iters" "${pairs[*]}" "$jar" "$fx" "C10-$size" \
  "${flags[@]}" "${jflags[@]+"${jflags[@]}"}")
mkdir -p "$out"; printf '%s\n' "$prov" > "$out/provenance.txt"
tools/host-info.sh > "$out/host.txt" 2>/dev/null || true
# J rows: a private, pinned PostgreSQL container (fsync and synchronous_commit on), removed at the end; nothing else touched
if printf '%s\n' "${rows[@]}" | grep -q '^J'; then
  pg=xmlith-p10-postgres; img=postgres@sha256:ef257d85f76e48da1c64832459b59fcaba1a4dac97bf5d7450c77753542eee94
  docker rm -f "$pg" >/dev/null 2>&1 || true
  docker run -d --rm --name "$pg" -e POSTGRES_USER=xmlith -e POSTGRES_PASSWORD=xmlith -e POSTGRES_DB=xmlith -p 127.0.0.1:55432:5432 "$img" \
    -c fsync=on -c synchronous_commit=on >/dev/null
  trap 'docker rm -f xmlith-p10-postgres >/dev/null 2>&1 || true' EXIT
  for _ in $(seq 60); do docker exec "$pg" pg_isready -U xmlith -d xmlith >/dev/null 2>&1 && break; sleep 1; done
  sleep 2
  { echo "postgres image: $img"; docker exec "$pg" psql -U xmlith -d xmlith -tAc "select version()";
    docker exec "$pg" psql -U xmlith -d xmlith -tAc "select name||'='||setting from pg_settings where name in ('fsync','synchronous_commit','default_transaction_isolation','wal_sync_method')"; } >> "$out/host.txt"
  flags+=(-Dxmlith.p10.jdbc=jdbc:postgresql://127.0.0.1:55432/xmlith -Dxmlith.p10.user=xmlith -Dxmlith.p10.password=xmlith)
fi
run_rows() {
  for ((i = 0; i < iters; i++)); do
    k=$((i % ${#rows[@]}))
    for ((j = 0; j < ${#rows[@]}; j++)); do
      r=${rows[$(((k + j) % ${#rows[@]}))]}
      java "${flags[@]}" -cp "$jar" io.github.xmlith.bench.p10.P10Run "$r" "$fx" target/p10/out 3 1 2>>"$out/stderr.log" | grep '^{' >> "$out/$r.jsonl"
    done
  done
}
# Host evidence (P10Qualification): start, during (the driver's row loop and, on Linux, a private PostgreSQL container's
# process tree are excluded from the interference measurement), end.
tools/host-info.sh --phase start > "$out/host-start.txt" || true
run_rows & bench=$!
pgpid=""; [ "$(uname)" = Linux ] && [ -n "${pg:-}" ] && pgpid=$(docker inspect -f '{{.State.Pid}}' "$pg" 2>/dev/null || true)
XMLITH_EXTRA_PIDS="$pgpid" tools/host-monitor.sh "$out/host-during.txt" "$bench" "${HOST_SAMPLE_SECONDS:-5}" & mon=$!
wait "$bench"
wait "$mon" || true
tools/host-info.sh --phase end > "$out/host-end.txt" || true
python3 -I tools/p10_summary.py "$mode" "$out" "${pairs[@]}" > "$out/summary.txt"
cat "$out/summary.txt"
