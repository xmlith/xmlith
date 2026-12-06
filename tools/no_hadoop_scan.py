"""No-Hadoop archive scan: fail if any jar (recursively, including nested jars) holds Hadoop classes under any prefix.

Usage: python3 -I tools/no_hadoop_scan.py ALLOWLIST JAR_OR_LIST... ('@file' reads one path per line).
Flags entries with a path segment named 'hadoop' (org/apache/hadoop/, shaded/.../hadoop/, relocated copies) and class
files whose simple name contains 'Hadoop' (compatibility shims). Parquet/compression format names are not flagged.
Exit 0: clean; 1: findings; 2: usage or unreadable archive.
"""
import io
import re
import sys
import zipfile

SEGMENT = re.compile(r'(^|/)hadoop(/|$)', re.IGNORECASE)
CLASS = re.compile(r'(^|/)[^/]*Hadoop[^/]*\.class$')


def scan(name, data, out, depth=0):
    try:
        z = zipfile.ZipFile(io.BytesIO(data) if data is not None else name)
    except (zipfile.BadZipFile, OSError) as e:
        out.append(f'{name}: unreadable archive ({e})')
        return False
    with z:
        for e in z.namelist():
            if SEGMENT.search(e) or CLASS.search(e):
                out.append(f'{name}!{e}')
            if e.endswith(('.jar', '.war', '.zip')) and depth < 4:
                scan(f'{name}!{e}', z.read(e), out, depth + 1)
    return True


def main(argv):
    if len(argv) < 3:
        print(__doc__)
        return 2
    allow = set()
    with open(argv[1], encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith('#'):
                allow.add(line.split()[0])
    paths = []
    for a in argv[2:]:
        if a.startswith('@'):
            with open(a[1:], encoding='utf-8') as f:
                paths += [p.strip() for p in f if p.strip()]
        else:
            paths.append(a)
    findings, unreadable = [], 0
    for p in sorted(set(paths)):
        if not scan(p, None, findings):
            unreadable += 1
    findings = [x for x in findings if x.split('!', 1)[-1] not in allow and 'unreadable' not in x] + \
        [x for x in findings if 'unreadable' in x]
    print(f'scanned {len(set(paths))} archives; findings {len(findings)}')
    for x in findings[:200]:
        print('  ' + x)
    return 2 if unreadable else (1 if findings else 0)


if __name__ == '__main__':
    sys.exit(main(sys.argv))
