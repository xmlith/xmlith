#!/usr/bin/env python3
"""Checks relative links in the repository's Markdown documentation.

Every link target that is not an absolute URL (http, https, mailto) must resolve to an existing file or directory,
relative to the Markdown file; '#fragment' parts are ignored, as are Jekyll/Liquid expressions. With --external, absolute
http(s) links are also requested (HEAD, then GET) and must answer below 400.

Usage: check-links.py [--external] [paths...]   (default: top-level *.md, docs/ and public-docs/ if present, .github/)
"""
import os
import re
import sys
import urllib.request

LINK = re.compile(r'(?<!\!)\[[^\]]*\]\(([^)\s]+)(?:\s+"[^"]*")?\)|^\s*\[[^\]]+\]:\s*(\S+)', re.M)
IMG = re.compile(r'!\[[^\]]*\]\(([^)\s]+)\)')
SKIP = ('http://', 'https://', 'mailto:', '{{', '{%')


def targets(text):
    text = re.sub(r'```.*?```', '', text, flags=re.S)
    text = re.sub(r'`[^`\n]*`', '', text)
    for m in LINK.finditer(text):
        yield m.group(1) or m.group(2)
    for m in IMG.finditer(text):
        yield m.group(1)


def main(argv):
    external = '--external' in argv
    paths = [a for a in argv if a != '--external']
    root = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
    if not paths:
        paths = [f for f in os.listdir(root) if f.endswith('.md')]
        paths += [p for p in ('docs', 'public-docs', '.github') if os.path.isdir(os.path.join(root, p))]
    files = []
    for p in paths:
        p = os.path.join(root, p)
        if os.path.isdir(p):
            for d, _, fs in os.walk(p):
                if os.sep + os.path.join('performance', 'evidence') in d:
                    continue  # verbatim measurement records: their internal references are kept as recorded
                files += [os.path.join(d, f) for f in fs if f.endswith('.md')]
        else:
            files.append(p)
    problems, checked, urls = [], 0, set()
    for md in sorted(files):
        text = open(md, encoding='utf-8').read()
        for t in targets(text):
            if t.startswith(('http://', 'https://')):
                urls.add(t)
                continue
            if t.startswith(SKIP) or t.startswith('#'):
                continue
            path = t.split('#', 1)[0]
            if not path:
                continue
            checked += 1
            full = os.path.normpath(os.path.join(os.path.dirname(md), path))
            if not os.path.exists(full):
                problems.append('%s: broken link %s' % (os.path.relpath(md, root), t))
    if external:
        for u in sorted(urls):
            try:
                req = urllib.request.Request(u, method='HEAD', headers={'User-Agent': 'link-check'})
                code = urllib.request.urlopen(req, timeout=20).status
            except Exception:
                try:
                    code = urllib.request.urlopen(urllib.request.Request(u, headers={'User-Agent': 'link-check'}), timeout=20).status
                except Exception as e:
                    code = str(e)
            if not isinstance(code, int) or code >= 400:
                problems.append('external link %s: %s' % (u, code))
    for p in problems:
        print(p)
    print('links: %d relative links checked in %d files%s, %d problems'
          % (checked, len(files), (', %d external' % len(urls)) if external else '', len(problems)))
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
