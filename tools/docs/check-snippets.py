#!/usr/bin/env python3
"""Keeps documentation code blocks identical to compiled, executed example sources.

A Markdown code block preceded by a marker line

    <!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#parse -->

must equal the region between the lines containing ``// tag::parse[]`` and ``// end::parse[]`` of that file
(common indentation removed). The example sources are compiled and run by the build (DocSnippetsTest), so every
marked block is known to compile and run.

Usage: check-snippets.py [--update] [paths...]   (default paths: README.md and docs/; public-docs/ if present)
Exit status 1 when a block differs, a marker points to a missing file or region, or a marker has no code block.
"""
import os
import re
import sys

MARKER = re.compile(r'^<!--\s*snippet:\s*(\S+?)#([A-Za-z0-9_.-]+)\s*-->\s*$')
FENCE = re.compile(r'^(\s*)(```+|~~~+)(.*)$')


def region(root, path, tag):
    full = os.path.join(root, path)
    if not os.path.isfile(full):
        raise LookupError('missing file %s' % path)
    lines = open(full, encoding='utf-8').read().split('\n')
    start = end = None
    for i, line in enumerate(lines):
        if start is None and ('tag::%s[]' % tag) in line:
            start = i + 1
        elif start is not None and ('end::%s[]' % tag) in line:
            end = i
            break
    if start is None or end is None:
        raise LookupError('missing region %s#%s' % (path, tag))
    body = [l for l in lines[start:end] if 'tag::' not in l and 'end::' not in l]
    indent = min((len(l) - len(l.lstrip(' ')) for l in body if l.strip()), default=0)
    return [l[indent:] if l.strip() else '' for l in body]


def process(root, md, update):
    lines = open(md, encoding='utf-8').read().split('\n')
    out, errors, i, changed = [], [], 0, False
    while i < len(lines):
        out.append(lines[i])
        m = MARKER.match(lines[i])
        i += 1
        if not m:
            continue
        j = i
        while j < len(lines) and not lines[j].strip():
            out.append(lines[j])
            j += 1
        f = FENCE.match(lines[j]) if j < len(lines) else None
        if not f:
            errors.append('%s:%d: snippet marker without a following code block' % (md, i))
            i = j
            continue
        fence = f.group(2)
        k = j + 1
        while k < len(lines) and not lines[k].strip().startswith(fence):
            k += 1
        have = lines[j + 1:k]
        try:
            want = region(root, m.group(1), m.group(2))
        except LookupError as e:
            errors.append('%s:%d: %s' % (md, i, e))
            out.extend(lines[j:k + 1])
            i = k + 1
            continue
        if have != want:
            if update:
                changed = True
            else:
                errors.append('%s:%d: block differs from %s#%s' % (md, i, m.group(1), m.group(2)))
        out.append(lines[j])
        out.extend(want if update else have)
        if k < len(lines):
            out.append(lines[k])
        i = k + 1
    if update and changed:
        open(md, 'w', encoding='utf-8').write('\n'.join(out))
    return errors


def main(argv):
    update = '--update' in argv
    paths = [a for a in argv if a != '--update']
    root = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
    if not paths:
        paths = [p for p in ('README.md', 'docs', 'public-docs') if os.path.exists(os.path.join(root, p))]
    files = []
    for p in paths:
        p = os.path.join(root, p)
        if os.path.isdir(p):
            for d, _, fs in os.walk(p):
                files += [os.path.join(d, f) for f in fs if f.endswith('.md')]
        else:
            files.append(p)
    errors, blocks = [], 0
    for md in sorted(files):
        text = open(md, encoding='utf-8').read()
        blocks += sum(1 for l in text.split('\n') if MARKER.match(l))
        errors += process(root, md, update)
    for e in errors:
        print(e)
    print('snippets: %d marked blocks in %d files, %d problems' % (blocks, len(files), len(errors)))
    return 1 if errors else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
