#!/usr/bin/env bash
# Aggregate CycloneDX SBOM (all modules, test scope included; gpl-bench profile where the local harness exists) and a license/checksum summary.
# Output: target/sbom/{sbom.json,summary.txt}. Components without license metadata are listed.
set -euo pipefail
cd "$(dirname "$0")/.."
# the isolated GPL comparator harness is local-only: include its profile only where it is present
GPL=(); [ -f xmlith-benchmarks-vtd/pom.xml ] && GPL=(-Pgpl-bench)
out=target/sbom; mkdir -p "$out"
./mvnw -B -q org.cyclonedx:cyclonedx-maven-plugin:2.9.1:makeAggregateBom ${GPL[@]+"${GPL[@]}"} -DoutputFormat=json -DoutputName=sbom \
  -DincludeTestScope=true -Dcyclonedx.skipNotDeployed=false >"$out/mvn.log" 2>&1 || { tail -20 "$out/mvn.log"; exit 1; }
cp target/sbom.json "$out/sbom.json"
python3 -I - "$out/sbom.json" >"$out/summary.txt" <<'PY'
import json, sys
c = json.load(open(sys.argv[1]))['components']
def lic(x):
    l = x.get('licenses') or []
    return ', '.join(sorted((e.get('license', {}).get('id') or e.get('license', {}).get('name') or e.get('expression') or '?') for e in l)) or 'NONE'
def sha(x):
    return next((h['content'] for h in x.get('hashes', []) if h['alg'] == 'SHA-256'), '-')
print('components', len(c))
for x in sorted(c, key=lambda x: (x.get('group', ''), x['name'])):
    print('%s:%s:%s | %s | sha256 %s' % (x.get('group', ''), x['name'], x.get('version', ''), lic(x), sha(x)))
bad = [x['name'] for x in c if 'hadoop' in (x.get('group', '') + x['name']).lower()]
print('hadoop components:', bad or 'none')
sys.exit(1 if bad else 0)
PY
tail -1 "$out/summary.txt"
