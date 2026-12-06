#!/usr/bin/env bash
# Deterministic A/B proxy for noisy hosts: instructions retired per native parse (macOS `time -l`; Linux `perf stat`).
#   tools/instr-ab.sh <fixture> <jarA> <jarB> [n=12]
# Per-parse instructions = (I(n) - I(2)) / (n - 2), cancelling JVM startup, class loading and most JIT work.
# Instructions are not time (IPC differs); use as a regression detector, never as a performance result.
set -euo pipefail
cd "$(dirname "$0")/.."
fx="$1"; a="$2"; b="$3"; n="${4:-12}"
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
cat > "$tmp/Loop.java" <<'J'
import java.nio.file.*; import io.github.xmlith.*; import io.github.xmlith.core.XmlEngine;
public class Loop { public static void main(String[] a) throws Exception {
  byte[] b = Files.readAllBytes(Path.of("testdata/generated/m0-v1/" + a[0] + ".xml")); int n = Integer.parseInt(a[1]);
  XmlEngine e = XmlEngine.secure(); long s = 0;
  for (int i = 0; i < n; i++) s += io.github.xmlith.bench.NativeConsumers.rawEvents(e.open(XmlSource.bytes(b)));
  System.out.println(s); } }
J
javac -cp "$a" -d "$tmp" "$tmp/Loop.java"
instr() { # <jar> <n>
  if [ "$(uname -s)" = Darwin ]; then
    /usr/bin/time -l java -Xmx2g -cp "$tmp:$1" Loop "$fx" "$2" 2>&1 >/dev/null | awk '/instructions retired/ {print $1}'
  else
    perf stat -x, -e instructions:u java -Xmx2g -cp "$tmp:$1" Loop "$fx" "$2" 2>&1 >/dev/null | awk -F, '/instructions/ {print $1}'
  fi
}
for j in "$a" "$b"; do
  i2=$(instr "$j" 2); in=$(instr "$j" "$n")
  echo "$(basename "$j") $fx per-parse-instructions $(( (in - i2) / (n - 2) ))"
done
