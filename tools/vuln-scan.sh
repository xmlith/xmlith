#!/usr/bin/env bash
# Dependency vulnerability scan: grype over the aggregate CycloneDX SBOM of tools/sbom.sh, matching LOCALLY against
# a downloaded advisory database. Nothing about the project leaves the host: external sources (Maven upstream lookups)
# and the update check are disabled; only the advisory database is downloaded (`grype db update`).
# Usage: tools/vuln-scan.sh <outdir>   (needs grype >= 0.121 on PATH; run tools/sbom.sh first or let this script run it)
# Output: <outdir>/{grype.json,summary.txt,control.json}; exit 1 if a match is High or Critical, 2 if the control fails.
set -euo pipefail
cd "$(dirname "$0")/.."
out=${1:?outdir}; mkdir -p "$out"
export GRYPE_CHECK_FOR_APP_UPDATE=false GRYPE_EXTERNAL_SOURCES_ENABLE=false GRYPE_DB_AUTO_UPDATE=false
[ -f target/sbom/sbom.json ] || tools/sbom.sh >/dev/null
grype db update >/dev/null 2>&1 || true
grype db check >/dev/null 2>&1 || true
grype sbom:target/sbom/sbom.json -o json --file "$out/grype.json" 2>"$out/grype.log"
# positive control: known-vulnerable Maven coordinates must match (proves purl matching works with this database)
python3 -I - >"$out/control-sbom.json" <<'PY'
import json
c = [("org.apache.logging.log4j", "log4j-core", "2.14.1"), ("com.fasterxml.jackson.core", "jackson-databind", "2.9.8"),
     ("org.postgresql", "postgresql", "42.2.5")]
print(json.dumps({"bomFormat": "CycloneDX", "specVersion": "1.5", "version": 1, "components": [
    {"type": "library", "group": g, "name": n, "version": v, "purl": f"pkg:maven/{g}/{n}@{v}?type=jar"} for g, n, v in c]}))
PY
grype sbom:"$out/control-sbom.json" -o json --file "$out/control.json" 2>/dev/null
{
  echo "scanner: $(grype version | awk '/^Version/{print "grype "$2}') (syft $(grype version | awk '/^Syft Version/{print $3}'))"
  grype db status | sed -n '2,4p'
  echo "external sources: disabled; update check: disabled; matching: local database"
  echo "sbom: target/sbom/sbom.json ($(git rev-parse --short HEAD 2>/dev/null || echo '?'))"
  python3 -I - "$out/grype.json" "$out/control.json" target/sbom/sbom.json <<'PY'
import json, sys
m = json.load(open(sys.argv[1]))['matches']
ctl = json.load(open(sys.argv[2]))['matches']
comp = json.load(open(sys.argv[3]))['components']
own = sum(1 for x in comp if x.get('group') == 'io.github.xmlith')
print('components: %d (%d own, %d third-party); without maven purl: %d' % (len(comp), own, len(comp) - own,
      sum(1 for x in comp if not x.get('purl', '').startswith('pkg:maven/'))))
print('matches: %d' % len(m))
for x in sorted(m, key=lambda x: (x['vulnerability']['severity'], x['artifact']['name'])):
    v, a = x['vulnerability'], x['artifact']
    print('  %s %s %s fix %s' % (v['severity'], v['id'], a.get('purl', a['name']), ','.join(v.get('fix', {}).get('versions', [])) or '-'))
print('control matches: %d (expected > 0)' % len(ctl))
sys.exit(2 if not ctl else 1 if any(x['vulnerability']['severity'] in ('High', 'Critical') for x in m) else 0)
PY
} | tee "$out/summary.txt"
