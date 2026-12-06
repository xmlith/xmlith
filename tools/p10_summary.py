#!/usr/bin/env python3
"""P10 measurement summaries (tools/p10.sh, tools/p10s.sh). Prints point estimates only, never a qualification verdict.

  p10_summary.py P10-v1  <dir> <pair>...   historical P10-v1 adapter summary (exact original text of tools/p10.sh)
  p10_summary.py P10S-v2 <dir>             historical supplementary P10S-v2 summary (exact original text of tools/p10s.sh;
                                           "never a P10 gate" is correct for that protocol)
  p10_summary.py P10-v2  <dir> <pair>...   prospective P10-v2 adapter rows (A1/Q1/Q2 mandatory; J1/J1B informational)
  p10_summary.py P10-v2-jdbc <dir>         prospective P10-v2 JDBC rows (J4/J4B, J1/J3B mandatory; others informational)

The measurement class (SCREENING or FORMAL) and every verdict come only from io.github.xmlith.bench.P10Qualification, which
reads the campaign's host evidence (docs/performance/methodology.md). Run with `python3 -I`.
"""
import json, statistics, sys, os

THRESHOLD = 0.90  # P10 (spec 19.3), unchanged in every protocol version


def historical_p10v1():
    import json, statistics, sys, os
    d = sys.argv[1]
    def load(r):
        return [json.loads(l) for l in open(os.path.join(d, r + '.jsonl'))]
    print('P10-v1 screening summary (median of measured iterations; SCREENING)')
    for p in sys.argv[2:]:
        a, b = p.split(':')
        ra, rb = load(a), load(b)
        ma, mb = statistics.median(x['nanos'] for x in ra), statistics.median(x['nanos'] for x in rb)
        rows, inb = ra[0]['rows'], ra[0]['inputBytes']
        sa = {x.get('outputSha256') for x in ra if x.get('outputSha256')}
        sb = {x.get('outputSha256') for x in rb if x.get('outputSha256')}
        eq = 'n/a (no output)' if not sa and not sb else ('EQUAL' if sa == sb and len(sa) == 1 else 'NOT EQUAL')
        for name, r, m in ((a, ra, ma), (b, rb, mb)):
            ns = [x['nanos'] for x in r]
            print('%-5s n=%d median %.1f ms (min %.1f max %.1f) %.0f rows/s %.1f MiB/s alloc %.0f B/record gc %s offHeapPeak %s output %s' % (
                name, len(r), m / 1e6, min(ns) / 1e6, max(ns) / 1e6, rows / (m / 1e9), inb / (m / 1e9) / 2**20,
                statistics.median(x['allocatedBytes'] for x in r) / rows, statistics.median(x['gcCount'] for x in r), r[0].get('offHeapPeak', '-'),
                r[0].get('outputBytes', '-')))
        print('%s/%s throughput ratio %.3f (threshold >= 0.90); allocation ratio %.3f; output digests %s' % (
            a, b, mb / ma, statistics.median(x['allocatedBytes'] for x in ra) / statistics.median(x['allocatedBytes'] for x in rb), eq))


def historical_p10sv2():
    import json, statistics as st, sys, os
    d = sys.argv[1]
    def load(r):
        return [json.loads(l) for l in open(os.path.join(d, r + '.jsonl'))]
    rss = {}
    for l in open(os.path.join(d, 'rss.txt')):
        r, i, b = l.split()
        rss.setdefault(r, []).append(int(b))
    rows = ['J1', 'J4', 'J4B', 'J3B', 'J1B', 'J2', 'J2B', 'R1', 'R4']
    R = {r: load(r) for r in rows}
    med = lambda r, k: st.median(x.get(k, 0) for x in R[r])
    print('P10S-v2 screening summary (median of %d measured iterations per row; SCREENING; supplementary, never a P10 gate)' % len(R['J1']))
    for r in rows:
        x = R[r]; ns = [y['nanos'] for y in x]; m = st.median(ns); n = x[0]['rows']; tx = med(r, 'transactions')
        ph = ' '.join('%s %.0f ms' % (k[:-5], med(r, k) / 1e6) for k in x[0] if k.endswith('Nanos') and k not in ('resumeNanos', 'firstNewCommitNanos'))
        print('%-4s n=%d median %.1f ms (min %.1f max %.1f) %.0f rows/s txn %d latency %.2f ms/txn alloc %.0f B/row gc %s RSS %.0f MiB ckdir %s B %s' % (
            r, len(x), m / 1e6, min(ns) / 1e6, max(ns) / 1e6, n / (m / 1e9), tx, (m / tx / 1e6) if tx else 0,
            med(r, 'allocatedBytes') / n, med(r, 'gcCount'), st.median(rss.get(r, [0])) / 2**20, int(med(r, 'checkpointDirBytes')), ph))
    dig = {r: {x.get('outputSha256') for x in R[r] if x.get('outputSha256')} for r in rows}
    allj = set().union(*dig.values())
    print('output digests of all rows: %s (%d distinct)' % ('EQUAL' if len(allj) == 1 else 'NOT EQUAL', len(allj)))
    print('temporary storage: source spool = input %d bytes for every BATCH row (J1, J4, R1, R4); checkpoint directory bytes above' % R['J1'][0]['inputBytes'])
    def ratio(a, b):
        return med(b, 'nanos') / med(a, 'nanos')
    print('J4/J4B throughput ratio %.3f (objective >= 0.90: %s)' % (ratio('J4', 'J4B'), 'MET' if ratio('J4', 'J4B') >= 0.90 else 'NOT MET'))
    for a, b in (('J1', 'J3B'), ('J4', 'J1B'), ('J4', 'J1'), ('J2', 'J2B'), ('J1', 'J1B')):
        print('%s/%s throughput ratio %.3f (reported, not judged%s)' % (a, b, ratio(a, b), '; P10-v1 reference value' if (a, b) == ('J1', 'J1B') else ''))
    for r in ('R1', 'R4'):
        print('%s recovery: resume %.0f ms (min %.0f max %.0f), first new commit after %.0f ms, verified batches %d' % (r, med(r, 'resumeNanos') / 1e6,
              min(x['resumeNanos'] for x in R[r]) / 1e6, max(x['resumeNanos'] for x in R[r]) / 1e6, med(r, 'firstNewCommitNanos') / 1e6, med(r, 'verifiedBatches')))


ROLE = {
    'A1/A1B': 'MANDATORY row (P10-v2, threshold >= 0.90; = P10-v1 definition)',
    'Q1/Q1B': 'MANDATORY row (P10-v2, threshold >= 0.90; = P10-v1 definition)',
    'Q2/Q2B': 'MANDATORY row (P10-v2, threshold >= 0.90; = P10-v1 definition)',
    'J4/J4B': 'MANDATORY row (P10-v2, threshold >= 0.90; database-marker recovery vs direct JDBC with matched timed durable '
              'marker writes, no resume path)',
    'J1/J3B': 'MANDATORY row (P10-v2, threshold >= 0.90; filesystem-checkpoint recovery vs direct JDBC with a matched timed '
              'forced checkpoint, counts only, no resume path)',
    'J1/J1B': 'INFORMATIONAL (historical P10-v1 row, reported for continuity; unequal guarantees; judged only under '
              'P10-v1, whose verdict NOT MET is permanent)',
    'J4/J1B': 'INFORMATIONAL (unequal guarantees; not judged)',
    'J4/J1': 'INFORMATIONAL (gain of the marker profile; not judged)',
    'J2/J2B': 'INFORMATIONAL (no recovery on either side; not judged)',
}
HEADER = ('Measurement class: decided only by io.github.xmlith.bench.P10Qualification from the host evidence (SCREENING '
          'unless a dedicated-host campaign qualifies as FORMAL); this summary states point estimates, never a verdict.')


def load(d, r):
    return [json.loads(l) for l in open(os.path.join(d, r + '.jsonl'))]


def v2_adapters(d, pairs):
    print('P10-v2 measurement summary — adapter rows (prospective protocol P10-v2; '
          'median of measured iterations)')
    print(HEADER)
    for p in pairs:
        a, b = p.split(':')
        ra, rb = load(d, a), load(d, b)
        ma, mb = statistics.median(x['nanos'] for x in ra), statistics.median(x['nanos'] for x in rb)
        rows, inb = ra[0]['rows'], ra[0]['inputBytes']
        sa = {x.get('outputSha256') for x in ra if x.get('outputSha256')}
        sb = {x.get('outputSha256') for x in rb if x.get('outputSha256')}
        eq = 'n/a (no output)' if not sa and not sb else ('EQUAL' if sa == sb and len(sa) == 1 else 'NOT EQUAL')
        for name, r, m in ((a, ra, ma), (b, rb, mb)):
            ns = [x['nanos'] for x in r]
            print('%-5s n=%d median %.1f ms (min %.1f max %.1f) %.0f rows/s %.1f MiB/s alloc %.0f B/record gc %s offHeapPeak %s output %s' % (
                name, len(r), m / 1e6, min(ns) / 1e6, max(ns) / 1e6, rows / (m / 1e9), inb / (m / 1e9) / 2**20,
                statistics.median(x['allocatedBytes'] for x in r) / rows, statistics.median(x['gcCount'] for x in r), r[0].get('offHeapPeak', '-'),
                r[0].get('outputBytes', '-')))
        print('%s/%s throughput ratio %.3f — %s; allocation ratio %.3f; output digests %s' % (
            a, b, mb / ma, ROLE.get(p.replace(':', '/'), 'INFORMATIONAL (not a P10-v2 row; not judged)'),
            statistics.median(x['allocatedBytes'] for x in ra) / statistics.median(x['allocatedBytes'] for x in rb), eq))


def v2_jdbc(d):
    rows = ['J1', 'J4', 'J4B', 'J3B', 'J1B', 'J2', 'J2B', 'R1', 'R4']
    R = {r: load(d, r) for r in rows}
    rss = {}
    if os.path.exists(os.path.join(d, 'rss.txt')):
        for l in open(os.path.join(d, 'rss.txt')):
            r, i, b = l.split()
            rss.setdefault(r, []).append(int(b))
    med = lambda r, k: statistics.median(x.get(k, 0) for x in R[r])
    print('P10-v2 measurement summary — JDBC rows (prospective protocol P10-v2; '
          'median of %d measured iterations per row)' % len(R['J1']))
    print(HEADER)
    for r in rows:
        x = R[r]; ns = [y['nanos'] for y in x]; m = statistics.median(ns); n = x[0]['rows']; tx = med(r, 'transactions')
        ph = ' '.join('%s %.0f ms' % (k[:-5], med(r, k) / 1e6) for k in x[0] if k.endswith('Nanos') and k not in ('resumeNanos', 'firstNewCommitNanos'))
        print('%-4s n=%d median %.1f ms (min %.1f max %.1f) %.0f rows/s txn %d latency %.2f ms/txn alloc %.0f B/row gc %s RSS %.0f MiB ckdir %s B %s' % (
            r, len(x), m / 1e6, min(ns) / 1e6, max(ns) / 1e6, n / (m / 1e9), tx, (m / tx / 1e6) if tx else 0,
            med(r, 'allocatedBytes') / n, med(r, 'gcCount'), statistics.median(rss.get(r, [0])) / 2**20, int(med(r, 'checkpointDirBytes')), ph))
    dig = {r: {x.get('outputSha256') for x in R[r] if x.get('outputSha256')} for r in rows}
    allj = set().union(*dig.values())
    print('output digests of all rows: %s (%d distinct)' % ('EQUAL' if len(allj) == 1 else 'NOT EQUAL', len(allj)))
    ev = lambda r, k: ('%d' % med(r, k)) if all(k in x for x in R[r]) else 'absent'
    print('guarantee evidence (median per run): J1 transactions %s checkpoint temp-write+force %s directory force %s; '
          'J3B transactions %s final durable checkpoint covers %s transactions; J4 transactions %s run records %s completion '
          'markers %s; J4B transactions %s committed marker rows %s completion rows %s final run record covers %s transactions' % (
              ev('J1', 'transactions'), ev('J1', 'checkpointTempWriteForceCount'), ev('J1', 'checkpointDirectoryForceCount'),
              ev('J3B', 'transactions'), ev('J3B', 'durableCheckpointTransactions'), ev('J4', 'transactions'), ev('J4', 'runRecordCount'),
              ev('J4', 'completionMarkerCount'), ev('J4B', 'transactions'), ev('J4B', 'markerRowCount'), ev('J4B', 'completionRowCount'),
              ev('J4B', 'runRecordTransactions')))
    ratio = lambda a, b: med(b, 'nanos') / med(a, 'nanos')
    for a, b in (('J4', 'J4B'), ('J1', 'J3B'), ('J4', 'J1B'), ('J4', 'J1'), ('J2', 'J2B'), ('J1', 'J1B')):
        print('%s/%s throughput ratio %.3f — %s' % (a, b, ratio(a, b), ROLE[a + '/' + b]))
    print('guarantee boundary: J4/J4B and J1/J3B match the timed durability operations per '
          'transaction, not end-to-end recovery; the direct baselines have no resume path (conservative for Xmlith; not '
          'evidence of identical recovery capabilities)')
    for r in ('R1', 'R4'):
        print('%s recovery: resume %.0f ms (min %.0f max %.0f), first new commit after %.0f ms, verified batches %d' % (r, med(r, 'resumeNanos') / 1e6,
              min(x['resumeNanos'] for x in R[r]) / 1e6, max(x['resumeNanos'] for x in R[r]) / 1e6, med(r, 'firstNewCommitNanos') / 1e6, med(r, 'verifiedBatches')))


def main(argv):
    if len(argv) < 3:
        sys.exit('usage: p10_summary.py P10-v1|P10S-v2|P10-v2|P10-v2-jdbc <dir> [pair...]')
    mode, d, pairs = argv[1], argv[2], argv[3:]
    if mode == 'P10-v1':
        sys.argv = [argv[0], d] + pairs
        historical_p10v1()
    elif mode == 'P10S-v2':
        sys.argv = [argv[0], d]
        historical_p10sv2()
    elif mode == 'P10-v2':
        v2_adapters(d, pairs)
    elif mode == 'P10-v2-jdbc':
        v2_jdbc(d)
    else:
        sys.exit('unknown protocol mode ' + mode)


if __name__ == '__main__':
    main(sys.argv)
