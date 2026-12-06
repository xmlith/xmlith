#!/usr/bin/env bash
# Resolved dependency graph with release classification: one `dependency:tree` per module (all scopes,
# -Pgpl-bench), classified by module role and Maven scope. Output: <outdir>/{tree.txt,classified.tsv,summary.txt}.
#   tools/dependency-classes.sh <outdir>     (offline; run after a full build)
set -euo pipefail
cd "$(dirname "$0")/.."
# the isolated GPL comparator harness is local-only: include its profile only where it is present
GPL=(); [ -f xmlith-benchmarks-vtd/pom.xml ] && GPL=(-Pgpl-bench)
out=${1:?outdir}; mkdir -p "$out"
./mvnw -B -o -q dependency:tree ${GPL[@]+"${GPL[@]}"} -DoutputType=text -DoutputFile="$PWD/$out/tree-\${project.artifactId}.txt" \
  -DappendOutput=false >"$out/mvn.log" 2>&1 || { tail -20 "$out/mvn.log"; exit 1; }
cat "$out"/tree-*.txt > "$out/tree.txt"
python3 -I - "$out" <<'PY'
import os, re, sys, collections
d = sys.argv[1]
core = {'xmlith-api', 'xmlith-core'}
library = {'xmlith-stax', 'xmlith-sax', 'xmlith-binding', 'xmlith-binding-processor', 'xmlith-schema-codegen', 'xmlith-validate', 'xmlith-validate-binding',
           'xmlith-query', 'xmlith-transform', 'xmlith-pipeline', 'xmlith-jaxp', 'xmlith-bom'}
optional = {'xmlith-arrow', 'xmlith-parquet', 'xmlith-jdbc', 'xmlith-saxon', 'xmlith-jaxb-jakarta', 'xmlith-simd'}
tool = {'xmlith-cli'}
testonly = {'xmlith-testkit', 'xmlith-binding-tests', 'xmlith-examples', 'xmlith-conformance'}
bench = {'xmlith-benchmarks', 'xmlith-benchmarks-vtd'}
rows = set()
for f in sorted(os.listdir(d)):
    if not f.startswith('tree-') or f == 'tree.txt':
        continue
    mod = f[5:-4]
    role = ('core' if mod in core else 'library' if mod in library else 'optional-adapter' if mod in optional else 'cli' if mod in tool
            else 'test-only-module' if mod in testonly else 'benchmark' if mod in bench else 'other')
    for line in open(os.path.join(d, f)).read().splitlines()[1:]:
        m = re.search(r'([\w.\-]+):([\w.\-]+):[\w.\-]+(?::[\w.\-]+)?:([\w.\-]+):(compile|runtime|test|provided|system|import)', line)
        if not m or m.group(1) == 'io.github.xmlith':
            continue
        scope = m.group(4)
        cls = 'test' if scope == 'test' else 'benchmark' if role == 'benchmark' else 'test' if role == 'test-only-module' else (
            'production' if role in ('core', 'library', 'cli') else 'optional' if role == 'optional-adapter' else role)
        if scope == 'provided':
            cls += '(provided)'
        rows.add((cls, f'{m.group(1)}:{m.group(2)}:{m.group(3)}', mod, scope))
with open(os.path.join(d, 'classified.tsv'), 'w') as o:
    o.write('class\tcoordinates\tmodule\tscope\n')
    for r in sorted(rows):
        o.write('\t'.join(r) + '\n')
by = collections.defaultdict(set)
for c, g, m, s in rows:
    by[c].add(g)
with open(os.path.join(d, 'summary.txt'), 'w') as o:
    for c in sorted(set(by) | {'production', 'optional', 'test', 'benchmark'}):
        o.write(f'{c}: {len(by.get(c, ()))} distinct third-party artifacts\n')
    core_deps = {g for c, g, m, s in rows if m in core and s != 'test'}
    o.write(f'core (xmlith-api, xmlith-core) non-test dependencies: {sorted(core_deps) or "none (JDK-only)"}\n')
print(open(os.path.join(d, 'summary.txt')).read())
PY
