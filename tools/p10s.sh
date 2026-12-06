#!/usr/bin/env bash
# P10 JDBC driver: tools/p10s.sh <label> [iterations=5]
#   PROTOCOL=P10-v2 (default): the prospective P10-v2 JDBC rows (docs/performance/methodology.md) - mandatory
#     J4/J4B and J1/J3B (>= 0.90); informational J1/J1B (historical P10-v1 row), J2/J2B, J4/J1B, J4/J1; R1/R4 recovery.
#     Output bench-results/p10-v2/<label>/. The measurement class (SCREENING or FORMAL) and the verdict are decided only by
#     io.github.xmlith.bench.P10Qualification from provenance.txt and the host-start/during/end evidence; summary.txt states
#     point estimates only.
#   PROTOCOL=P10S-v2: the historical supplementary protocol (docs/performance/methodology.md), which is
#     never a P10 gate; output <label>/ with its original summary text.
# Rows J1 J4 J4B J3B J1B J2 J2B R1 R4, rotated per iteration, each in a fresh JVM (3 warm-up + 1 measured) under
# /usr/bin/time (peak RSS). Fixture C10-100K (testdata/manifests/c10-v1.sha256). Env: HOST_SAMPLE_SECONDS (default 5).
set -euo pipefail
cd "$(dirname "$0")/.."
label=$1; iters=${2:-5}
protocol=${PROTOCOL:-P10-v2}
case "$protocol" in
  P10-v2) out=bench-results/p10-v2/$label; mode=P10-v2-jdbc ;;
  P10S-v2) out=bench-results/m9r-p10s/$label; mode=P10S-v2 ;;
  *) echo "PROTOCOL must be P10-v2 or P10S-v2 (P10-v1 JDBC row J1/J1B: tools/p10.sh)" >&2; exit 2 ;;
esac
rows=(J1 J4 J4B J3B J1B J2 J2B R1 R4)
[ -e "$out" ] && { echo "refusing to overwrite $out" >&2; exit 2; }
jar=xmlith-benchmarks/target/benchmarks.jar; [ -f "$jar" ] || { echo "build xmlith-benchmarks first" >&2; exit 2; }
fx=target/p10/c10-100K.xml; mkdir -p target/p10
want=$(grep "  C10-100K\$" testdata/manifests/c10-v1.sha256 | cut -c1-64)
if [ ! -f "$fx" ] || [ "$(shasum -a 256 "$fx" | cut -c1-64)" != "$want" ]; then
  # fixture-generator classpath (not produced by the build, needs the modules installed: runbook)
  [ -f xmlith-pipeline/target/cp.txt ] || ./mvnw -B -q -o dependency:build-classpath -pl xmlith-pipeline \
    -Dmdep.outputFile="$PWD/xmlith-pipeline/target/cp.txt" >/dev/null
  cp="xmlith-pipeline/target/test-classes:xmlith-pipeline/target/classes:$(cat xmlith-pipeline/target/cp.txt)"
  java -cp "$cp" io.github.xmlith.pipeline.typed.TypedFeedGenerator "$fx" 100000 >/dev/null
  [ "$(shasum -a 256 "$fx" | cut -c1-64)" = "$want" ] || { echo "fixture checksum mismatch" >&2; exit 1; }
fi
flags=(-Xmx2g -Dxmlith.p10.jdbc=jdbc:postgresql://127.0.0.1:55432/xmlith -Dxmlith.p10.user=xmlith -Dxmlith.p10.password=xmlith)
prov=$(tools/p10-provenance.sh "$protocol" jdbc-100K tools/p10s.sh "$label" "$iters" "${rows[*]}" "$jar" "$fx" C10-100K "${flags[@]}")
mkdir -p "$out"; printf '%s\n' "$prov" > "$out/provenance.txt"
tools/host-info.sh > "$out/host.txt" 2>/dev/null || true
echo "jar sha256 $(shasum -a 256 "$jar" | cut -c1-64); revision $(git rev-parse --short HEAD)" >> "$out/host.txt"
pg=xmlith-p10-postgres; img=postgres@sha256:ef257d85f76e48da1c64832459b59fcaba1a4dac97bf5d7450c77753542eee94
docker rm -f "$pg" >/dev/null 2>&1 || true
docker run -d --rm --name "$pg" -e POSTGRES_USER=xmlith -e POSTGRES_PASSWORD=xmlith -e POSTGRES_DB=xmlith -p 127.0.0.1:55432:5432 "$img" \
  -c fsync=on -c synchronous_commit=on >/dev/null
trap 'docker rm -f xmlith-p10-postgres >/dev/null 2>&1 || true' EXIT
for _ in $(seq 60); do docker exec "$pg" pg_isready -U xmlith -d xmlith >/dev/null 2>&1 && break; sleep 1; done
sleep 2
{ echo "postgres image: $img"; docker exec "$pg" psql -U xmlith -d xmlith -tAc "select version()";
  docker exec "$pg" psql -U xmlith -d xmlith -tAc "select name||'='||setting from pg_settings where name in ('fsync','synchronous_commit','default_transaction_isolation','wal_sync_method')"; } >> "$out/host.txt"
if [ "$(uname)" = Darwin ]; then tflag=-l; else tflag=-v; fi
run_rows() {
  for ((i = 0; i < iters; i++)); do
    k=$((i % ${#rows[@]}))
    for ((j = 0; j < ${#rows[@]}; j++)); do
      r=${rows[$(((k + j) % ${#rows[@]}))]}
      /usr/bin/time $tflag java "${flags[@]}" -cp "$jar" io.github.xmlith.bench.p10.P10Run "$r" "$fx" target/p10/out 3 1 \
        2>"$out/time-$r-$i.txt" | grep '^{' >> "$out/$r.jsonl"
      rss=$(awk '/maximum resident set size/{print $1} /Maximum resident set size/{print $NF * 1024}' "$out/time-$r-$i.txt" | head -1)
      echo "$r $i ${rss:-0}" >> "$out/rss.txt"
      grep -v -i 'resident\|page\|swap\|context\|signals\|messages\|block\|time\|cycles\|instructions\|footprint\|^ *[0-9]' "$out/time-$r-$i.txt" >> "$out/stderr.log" || true
      rm "$out/time-$r-$i.txt"
    done
  done
}
# Host evidence (P10Qualification): start, during (the driver's row loop and, on Linux, the private PostgreSQL container's
# process tree are excluded from the interference measurement), end.
tools/host-info.sh --phase start > "$out/host-start.txt" || true
run_rows & bench=$!
pgpid=""; [ "$(uname)" = Linux ] && pgpid=$(docker inspect -f '{{.State.Pid}}' "$pg" 2>/dev/null || true)
XMLITH_EXTRA_PIDS="$pgpid" tools/host-monitor.sh "$out/host-during.txt" "$bench" "${HOST_SAMPLE_SECONDS:-5}" & mon=$!
wait "$bench"
wait "$mon" || true
tools/host-info.sh --phase end > "$out/host-end.txt" || true
python3 -I tools/p10_summary.py "$mode" "$out" > "$out/summary.txt"
cat "$out/summary.txt"
