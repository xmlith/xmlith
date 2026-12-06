/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * See the NOTICE file distributed with this work for copyright ownership.
 */
package io.github.xmlith.core.internal;

import io.github.xmlith.XmlLocation;

/**
 * Line/column tracking fed by the scanner (replaces lazy re-scanning).
 *
 * <p>Every CR and LF is consumed individually by some scanner path (they are candidates of every
 * word-at-a-time mask and handled on the slow path); at each such site the scanner calls
 * {@link #cr} or {@link #lf} with the byte's absolute offset. Line ends follow XML 1.0 line-end
 * normalization: a CR, or an LF not directly preceded by a CR (also across tokens and refills).
 *
 * <p>Token-start state (line, line start, code points of that line already discarded from the window)
 * is saved lazily, at the first line end consumed inside a token (keyed by the token's absolute
 * start); a token without line ends simply uses the current state, so tokens cost nothing and only
 * line ends do. Event locations come from that state; columns
 * are counted in Unicode code points forward from the last resolved position on the same line, so
 * calling {@code location()} on every event is linear even for one very long line. Error locations
 * scan forward from the token start (bounded by the token). There is no full-document pass:
 * END_DOCUMENT costs a column count over the last line only.
 */
public final class LocationTracker {
    // scan-position state
    private long lineEnds;
    private long lineStart;
    private long lastCr = -2;
    private long curDisc;          // code points of the current line discarded from the window

    // token-start state, saved at the first line end of the token whose absolute start is snapAbs
    private long snapAbs = -1;
    private long snapLine;         // line ends before snapAbs
    private long snapLineStart;
    private long snapDisc;
    private boolean snapPrevCr;

    // forward column cache
    private long cLineStart = -1;
    private long cAbs;
    private long cCount;

    private long work;             // bytes examined for columns/errors (complexity evidence)

    public LocationTracker(long startOffset) {
        lineStart = startOffset;
        snapAbs = startOffset;
        snapLineStart = startOffset;
    }

    // token-start copy of the scan position, for nonblocking replay. Only the scan position changes inside
    // a scan: the token snapshot (snap*) saved by a partial scan describes the same token start the retry uses, and
    // the column cache and discard accounting change only outside scans (event(), beforeDiscard in feed()).
    private long mLineEnds;
    private long mLineStart;
    private long mLastCr;
    private long mCurDisc;

    void mark() {
        mLineEnds = lineEnds;
        mLineStart = lineStart;
        mLastCr = lastCr;
        mCurDisc = curDisc;
    }

    void rewind() {
        lineEnds = mLineEnds;
        lineStart = mLineStart;
        lastCr = mLastCr;
        curDisc = mCurDisc;
    }

    /**
     * Continues the location of an enclosing document (parallel record fragments): the byte at absolute
     * {@code abs} is at {@code line}:{@code column} (1-based), and its line began before the fragment.
     */
    void continueAt(long abs, long line, long column) {
        lineEnds = line - 1;
        lineStart = abs;
        curDisc = 0;
        lastCr = -2;
        snapAbs = -1;
        cLineStart = -1;
        fragStart = abs;
        fragCol = column - 1;
    }

    /** First line of a fragment: its columns start at {@link #fragCol} + 1; -1 when not a fragment. */
    private long fragStart = -1;
    private long fragCol;

    /** Restarts tracking for a new document (session reuse) without allocating. */
    void reset() {
        fragStart = -1;
        fragCol = 0;
        lineEnds = 0;
        lineStart = 0;
        lastCr = -2;
        curDisc = 0;
        snapAbs = -1;
        snapLine = 0;
        snapLineStart = 0;
        snapDisc = 0;
        snapPrevCr = false;
        cLineStart = -1;
        cAbs = 0;
        cCount = 0;
        work = 0;
    }

    /** A CR at absolute offset {@code a} was consumed inside the token that starts at absolute {@code tok}. */
    void cr(long a, long tok) {
        if (snapAbs != tok) {
            save(tok);
        }
        lineEnds++;
        lastCr = a;
        lineStart = a + 1;
        curDisc = 0;
    }

    /** An LF at absolute offset {@code a} was consumed inside the token that starts at absolute {@code tok}. */
    void lf(long a, long tok) {
        if (snapAbs != tok) {
            save(tok);
        }
        if (lastCr != a - 1) {
            lineEnds++;
        }
        lineStart = a + 1;
        curDisc = 0;
    }

    /** Saves the current (= token-start) state before the token's first line end. */
    private void save(long a) {
        snapAbs = a;
        snapLine = lineEnds;
        snapLineStart = lineStart;
        snapDisc = curDisc;
        snapPrevCr = lastCr == a - 1;
    }

    /** Called before the window discards bytes below absolute {@code newBase}. */
    public void beforeDiscard(byte[] buf, long base, long newBase) {
        if (lineStart < newBase) {
            curDisc += codePoints(buf, base, Math.max(lineStart, base), newBase);
        }
        if (snapAbs >= 0 && snapLineStart < newBase) {
            snapDisc = snapLineStart == lineStart ? curDisc
                    : snapDisc + codePoints(buf, base, Math.max(snapLineStart, base), newBase);
        }
        if (cLineStart >= 0 && cAbs < newBase) {
            cCount += codePoints(buf, base, Math.max(cAbs, base), newBase);
            cAbs = newBase;
        }
    }

    /** Location of the event that starts at the last snapshot ({@code e} is its absolute offset). */
    public XmlLocation event(byte[] buf, long base, long e) {
        boolean saved = snapAbs == e;
        long line = saved ? snapLine : lineEnds;
        long ls = saved ? snapLineStart : lineStart;
        long disc = saved ? snapDisc : curDisc;
        if (ls > e) {
            return at(buf, base, e, e); // defensive: never report a line start after the position
        }
        long col;
        if (cLineStart == ls && cAbs <= e) {
            cCount += codePoints(buf, base, cAbs, e);
            col = cCount;
        } else {
            col = ls >= base ? codePoints(buf, base, ls, e) : disc + codePoints(buf, base, base, e);
            if (ls == fragStart) {
                col += fragCol;
            }
            cCount = col;
        }
        cLineStart = ls;
        cAbs = e;
        return new XmlLocation(e, line + 1, col + 1);
    }

    /**
     * Location of an arbitrary offset {@code a} at or after the start {@code tok} (absolute) of the
     * current token (errors): scans forward from the token start. Offset only otherwise.
     */
    public XmlLocation at(byte[] buf, long base, long tok, long a) {
        if (a < tok || tok < base) {
            return new XmlLocation(a, -1, -1);
        }
        boolean saved = snapAbs == tok;
        long line = saved ? snapLine : lineEnds;
        long ls = saved ? snapLineStart : lineStart;
        long disc = saved ? snapDisc : curDisc;
        boolean prevCr = saved ? snapPrevCr : lastCr == tok - 1;
        if (!saved && ls > tok) {
            return new XmlLocation(a, -1, -1); // line ends past the token start without a saved state (not expected)
        }
        int end = (int) (a - base);
        work += a - tok;
        for (int i = (int) (tok - base); i < end; i++) {
            byte c = buf[i];
            if (c == '\r') {
                line++;
                ls = base + i + 1;
                disc = 0;
                prevCr = true;
            } else if (c == '\n') {
                if (!prevCr) {
                    line++;
                }
                ls = base + i + 1;
                disc = 0;
                prevCr = false;
            } else {
                prevCr = false;
            }
        }
        long col = ls >= base ? codePoints(buf, base, ls, a) : disc + codePoints(buf, base, base, a);
        if (ls == fragStart) {
            col += fragCol;
        }
        return new XmlLocation(a, line + 1, col + 1);
    }

    /** Bytes examined for columns and error locations (test evidence that location resolution is linear). */
    public long work() {
        return work;
    }

    private static final long LOW7 = 0x7F7F7F7F7F7F7F7FL;

    private static long laneSum(long acc) {
        long x = (acc & 0x00FF00FF00FF00FFL) + ((acc >>> 8) & 0x00FF00FF00FF00FFL);
        return (x * 0x0001000100010001L) >>> 48;
    }

    private static long exact(long t) {
        return ~(((t & LOW7) + LOW7) | t) & Swar.HIGHS;
    }

    /** Code points (UTF-8 non-continuation bytes) in absolute range [from, to) of the window starting at {@code base}. */
    private long codePoints(byte[] buf, long base, long from, long to) {
        int i = (int) (from - base);
        int e = (int) (to - base);
        if (e <= i) {
            return 0;
        }
        work += e - i;
        long n = 0;
        long acc = 0;
        int k = 0;
        for (; i + 8 <= e; i += 8) {
            acc += (~exact((Swar.word(buf, i) & 0xC0C0C0C0C0C0C0C0L) ^ Swar.HIGHS) & Swar.HIGHS) >>> 7;
            if (++k == 255) {
                n += laneSum(acc);
                acc = 0;
                k = 0;
            }
        }
        n += laneSum(acc);
        for (; i < e; i++) {
            if ((buf[i] & 0xC0) != 0x80) {
                n++;
            }
        }
        return n;
    }
}
