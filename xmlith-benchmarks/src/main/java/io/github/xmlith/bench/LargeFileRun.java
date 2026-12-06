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
package io.github.xmlith.bench;

import java.io.OutputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import io.github.xmlith.GzipLimits;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.AsyncXmlFeeder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordTransform;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Development-scale qualification (P789-v1 P7 contract; SCREENING on this host). Modes:
 * <ul>
 * <li>{@code check <C08.xml> [gz]}: (A) the P7 contract - sequential C08 -> NDJSON (24 fields, filter active, no validation) to a
 * SHA-256 + count stream with 256 MiB managed memory; (B) the same with 8 parallel workers: digest must equal (A);
 * (C) record start offsets (blocking cursor, through a record sink) equal the generator's {@code .offsets} - above 4 GiB
 * for 10 GiB inputs; (D) the nonblocking feeder (64 KiB chunks) reports the same offsets and record count; (E, if
 * {@code gz} is given) the gzip-compressed file yields (A)'s digest and counts.</li>
 * <li>{@code stress <C08.xml> <minutes>}: alternates parallel ordered/unordered and sequential runs with a throttled sink
 * (backpressure) for the given time; every ordered run's digest must equal the first; heap after GC is sampled per
 * run (stability).</li>
 * </ul>
 * Peak RSS is measured outside (`/usr/bin/time`). Run with {@code -Xmx512m}.
 */
public final class LargeFileRun {
    private LargeFileRun() {
    }

    static final class Hashing extends OutputStream {
        final MessageDigest md;
        long n;
        final long throttleEvery;

        Hashing(long throttleEvery) throws Exception {
            md = MessageDigest.getInstance("SHA-256");
            this.throttleEvery = throttleEvery;
        }

        @Override
        public void write(int b) {
            md.update((byte) b);
            n++;
        }

        @Override
        public void write(byte[] b, int o, int l) {
            md.update(b, o, l);
            long before = n;
            n += l;
            if (throttleEvery > 0 && before / throttleEvery != n / throttleEvery) {
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        String hex() {
            return HexFormat.of().formatHex(md.digest());
        }
    }

    static TransformPlan p7Plan() {
        Namespaces ns = Namespaces.of("f", C08Feed.NS);
        RecordTransform t = Transform.records("/f:feed/f:rec", ns).filter("f:active = 'true'").required("id", "@id", FieldType.LONG)
                .required("seq", "@seq", FieldType.LONG);
        for (int k = 1; k <= 8; k++) {
            t.required("s" + k, "f:s" + k, FieldType.STRING);
        }
        FieldType[] it = {FieldType.LONG, FieldType.LONG, FieldType.INT, FieldType.INT, FieldType.LONG, FieldType.INT};
        for (int k = 1; k <= 6; k++) {
            t.required("i" + k, "f:i" + k, it[k - 1]);
        }
        for (int k = 1; k <= 5; k++) {
            t.required("d" + k, "f:d" + k, FieldType.DECIMAL);
        }
        t.required("date1", "f:date1", FieldType.DATE).required("date2", "f:date2", FieldType.DATE).required("ts", "f:ts",
                FieldType.OFFSET_DATE_TIME).required("active", "f:active", FieldType.BOOLEAN).required("flag", "f:flag", FieldType.BOOLEAN);
        return t.toNdjson();
    }

    static XmlEngine engine() {
        return XmlEngine.builder().limits(XmlLimits.secureDefaults().toBuilder().maxInputBytes(Long.MAX_VALUE / 4).maxOutputBytes(
                Long.MAX_VALUE / 4).maxWorkingMemoryBytes(256L << 20).build()).build();
    }

    static long gcCount() {
        long n = 0;
        for (GarbageCollectorMXBean g : ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0, g.getCollectionCount());
        }
        return n;
    }

    static long heapPeak() {
        long p = 0;
        for (MemoryPoolMXBean m : ManagementFactory.getMemoryPoolMXBeans()) {
            if (m.getType() == MemoryType.HEAP) {
                p += m.getPeakUsage().getUsed();
            }
        }
        return p;
    }

    record Result(String digest, long seen, long emitted, long bytes, double seconds, long managed, String execution) {
    }

    static Result run(XmlEngine e, TransformPlan plan, XmlSource src, PipelineOptions o, long throttle) throws Exception {
        Hashing h = new Hashing(throttle);
        long t0 = System.nanoTime();
        TransformReport r = Pipeline.run(e, plan, src, OutputTarget.stream(h), o);
        double s = (System.nanoTime() - t0) / 1e9;
        if (!r.committed()) {
            throw new IllegalStateException("run failed: " + r.failure());
        }
        return new Result(h.hex(), r.recordsSeen(), r.emitted(), h.n, s, r.managedHighWater(), r.execution());
    }

    public static void main(String[] a) throws Exception {
        String mode = a[0];
        Path f = Path.of(a[1]);
        XmlEngine e = engine();
        TransformPlan plan = p7Plan();
        PipelineOptions seq = PipelineOptions.provisional().withMaxOutputBytes(Long.MAX_VALUE / 4);
        long size = Files.size(f);
        long expectRecords = Long.parseLong(Files.readString(Path.of(f + ".records")).strip());
        List<String> out = new ArrayList<>();
        out.add("input " + f.getFileName() + " bytes=" + size + " records=" + expectRecords + " jvm-max-heap=" + Runtime.getRuntime().maxMemory()
                + " cpus=" + Runtime.getRuntime().availableProcessors());
        if (mode.equals("check")) {
            long g0 = gcCount();
            Result A = run(e, plan, XmlSource.path(f), seq, 0);
            out.add(String.format("A sequential (P7 contract): %.1f s, %.1f MiB/s, seen=%d emitted=%d out=%d B sha256=%s managedHighWater=%d B "
                    + "gc=%d heapPeak=%d B", A.seconds, size / 1048576.0 / A.seconds, A.seen, A.emitted, A.bytes, A.digest, A.managed,
                    gcCount() - g0, heapPeak()));
            check(A.seen == expectRecords, "A: records seen " + A.seen + " != generator " + expectRecords);
            check(A.managed <= 256L << 20, "A: managed above 256 MiB");
            Result B = run(e, plan, XmlSource.path(f), seq.parallel(ParallelOptions.workers(8).withMemory(16L << 20, 1L << 30)
                    .withCredits(32L << 20)), 0);
            out.add(String.format("B parallel(8): %.1f s, %.1f MiB/s, sha256=%s (%s) [%s]", B.seconds, size / 1048576.0 / B.seconds, B.digest,
                    B.digest.equals(A.digest) ? "= A" : "DIFFERS", B.execution));
            check(B.digest.equals(A.digest) && B.emitted == A.emitted, "B digest differs from A");
            Map<Long, Long> expected = new TreeMap<>();
            for (String line : Files.readAllLines(Path.of(f + ".offsets"))) {
                String[] p = line.split(" ");
                expected.put(Long.parseLong(p[0]), Long.parseLong(p[1]));
            }
            Map<Long, Long> got = new TreeMap<>();
            RecordSink capture = new RecordSink() {
                public void open(OutputShape s) {
                }

                public void accept(RecordView v) {
                }

                public void finish() {
                }

                public void abort(io.github.xmlith.XmlException x) {
                }
            };
            TransformPlan all = Transform.records("/f:feed/f:rec", Namespaces.of("f", C08Feed.NS)).required("seq", "@seq", FieldType.LONG)
                    .toSink();
            RecordSink offs = new RecordSink() {
                public void open(OutputShape s) {
                }

                public void accept(RecordView v) {
                    Long ex = expected.get(v.ordinal());
                    if (ex != null) {
                        got.put(v.ordinal(), v.sourceOffset());
                    }
                }

                public void finish() {
                }

                public void abort(io.github.xmlith.XmlException x) {
                }
            };
            long t0 = System.nanoTime();
            TransformReport rc = Pipeline.run(e, all, XmlSource.path(f), OutputTarget.sink(offs), seq);
            check(rc.committed(), "C failed: " + rc.failure());
            out.add(String.format("C blocking offsets: %.1f s, %d sampled records, max offset %d (> 4 GiB: %s), equal to generator: %s",
                    (System.nanoTime() - t0) / 1e9, got.size(), got.isEmpty() ? -1 : ((TreeMap<Long, Long>) got).lastEntry().getValue(),
                    got.values().stream().anyMatch(x -> x > (4L << 30)), got.equals(expected)));
            check(got.equals(expected), "C offsets differ: " + got + " vs " + expected);
            capture.finish();
            t0 = System.nanoTime();
            Map<Long, Long> asyncGot = new TreeMap<>();
            long recs = 0;
            try (AsyncXmlFeeder fd = e.openAsync(); FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
                ByteBuffer buf = ByteBuffer.allocate(64 * 1024);
                buf.flip(); // empty
                boolean done = false;
                while (!done) {
                    switch (fd.poll()) {
                        case EVENT -> {
                            XmlCursor c = fd.cursor();
                            if (c.event() == XmlEvent.START_ELEMENT && c.depth() == 2) {
                                if (expected.containsKey(recs)) {
                                    asyncGot.put(recs, c.location().byteOffset());
                                }
                                recs++;
                            }
                        }
                        case NEED_INPUT -> {
                            while (fd.needsInput()) {
                                if (!buf.hasRemaining()) {
                                    buf.clear();
                                    if (ch.read(buf) < 0) {
                                        buf.flip();
                                        fd.endOfInput();
                                        break;
                                    }
                                    buf.flip();
                                }
                                fd.feed(buf);
                            }
                        }
                        case END -> done = true;
                        case ERROR -> throw fd.failure();
                    }
                }
            }
            out.add(String.format("D feeder offsets (64 KiB chunks): %.1f s, records=%d, equal to generator: %s", (System.nanoTime() - t0) / 1e9,
                    recs, asyncGot.equals(expected) && recs == expectRecords));
            check(asyncGot.equals(expected) && recs == expectRecords, "D feeder differs: " + asyncGot + " records " + recs);
            if (a.length > 2) {
                Path gz = Path.of(a[2]);
                XmlSource.Gzip src = XmlSource.gzip(XmlSource.path(gz), GzipLimits.secureDefaults().withMaxCompressedBytes(Long.MAX_VALUE / 4)
                        .withMaxDecompressedBytes(Long.MAX_VALUE / 4));
                Result E = run(e, plan, src, seq, 0);
                out.add(String.format("E gzip (%d → %d bytes, %d members): %.1f s, %.1f MiB/s decompressed, sha256 %s", src.stats().compressedBytes(),
                        src.stats().decompressedBytes(), src.stats().members(), E.seconds, size / 1048576.0 / E.seconds, E.digest.equals(A.digest)
                        ? "= A" : "DIFFERS"));
                check(E.digest.equals(A.digest) && src.stats().decompressedBytes() == size, "E gzip result differs");
            }
        } else {
            double minutes = Double.parseDouble(a[2]);
            Path work = Files.createTempDirectory(f.toAbsolutePath().getParent(), "stress-out");
            java.lang.management.ThreadMXBean tm = ManagementFactory.getThreadMXBean();
            java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
            java.util.function.LongSupplier fds = () -> os instanceof com.sun.management.UnixOperatingSystemMXBean u ? u.getOpenFileDescriptorCount() : -1;
            // watchdog: a deadlock, or a run far beyond its expected time, fails the stress test with a thread dump
            final long[] runStart = {System.nanoTime()};
            final double[] limitS = {600};
            Thread dog = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    long[] dl = tm.findDeadlockedThreads();
                    double el = (System.nanoTime() - runStart[0]) / 1e9;
                    if (dl != null || el > limitS[0]) {
                        System.out.println((dl != null ? "DEADLOCK" : "HUNG RUN (" + el + " s)") + "\n" + java.util.Arrays.toString(
                                tm.dumpAllThreads(true, true)));
                        Runtime.getRuntime().halt(70);
                    }
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }, "stress-watchdog");
            dog.setDaemon(true);
            dog.start();
            long end = System.nanoTime() + (long) (minutes * 60e9);
            String ref = null;
            int i = 0;
            long totalBytes = 0;
            long totalRecords = 0;
            long cancels = 0;
            long fd0 = fds.getAsLong();
            long fdMax = fd0;
            long heapMin = Long.MAX_VALUE;
            long heapMax = 0;
            double seqSeconds = 0;
            double parSeconds = 0;
            long creditWaitMs = 0;
            long lateCancels = 0;
            long maxCancelMs = 0;
            SplittableRandomHolder rnd = new SplittableRandomHolder(9001);
            long t0 = System.nanoTime();
            while (System.nanoTime() < end) {
                int k = i % 4;
                String kind = switch (k) {
                    case 0 -> "parallel-ordered-throttled";
                    case 1 -> "parallel-unordered";
                    case 2 -> "sequential-staged-file";
                    default -> "parallel-cancelled";
                };
                ParallelOptions po = ParallelOptions.workers(8).withMemory(16L << 20, 1L << 30).withCredits(16L << 20);
                runStart[0] = System.nanoTime();
                limitS[0] = Math.max(120, seqSeconds * 6);
                String line;
                if (k == 3) {
                    io.github.xmlith.transform.RunControl rc = new io.github.xmlith.transform.RunControl();
                    // cancel at a random 10..80 % of the fastest parallel run seen, so nearly every cancel lands mid-run
                    long delay = Math.max(1, (long) (parSeconds * 1000 * (0.1 + 0.7 * rnd.r.nextDouble())));
                    final long[] cancelAt = {0};
                    Thread canceller = new Thread(() -> {
                        try {
                            Thread.sleep(delay);
                        } catch (InterruptedException ie) {
                            return;
                        }
                        cancelAt[0] = System.nanoTime();
                        rc.cancel();
                    });
                    canceller.start();
                    Hashing h = new Hashing(0);
                    TransformReport r = Pipeline.run(e, plan, XmlSource.path(f), OutputTarget.stream(h), seq.withControl(rc).parallel(po));
                    long tc = System.nanoTime();
                    canceller.join();
                    boolean before = cancelAt[0] != 0 && cancelAt[0] < tc;
                    if (r.committed()) {
                        // legitimate only if the run had returned before cancel() was called
                        check(!before, "run " + i + ": cancel requested " + (tc - cancelAt[0]) / 1_000_000 + " ms before return, yet COMMITTED");
                        lateCancels++;
                        line = String.format("cancel after %d ms arrived after completion (run %.0f ms)", delay, (tc - runStart[0]) / 1e6);
                    } else {
                        check(r.failure() != null && r.failure().code() == io.github.xmlith.XmlErrorCode.CANCELLED, "run " + i
                                + ": not CANCELLED: " + r.status() + " " + r.failure());
                        double afterCancel = (tc - cancelAt[0]) / 1e9;
                        check(afterCancel < 5, "run " + i + ": cancellation took " + afterCancel + " s");
                        maxCancelMs = Math.max(maxCancelMs, (long) (afterCancel * 1000));
                        cancels++;
                        line = String.format("cancel after %d ms, returned %.0f ms later, seen=%d", delay, afterCancel * 1000, r.recordsSeen());
                    }
                } else {
                    PipelineOptions o = switch (k) {
                        case 0 -> seq.parallel(po);
                        case 1 -> seq.parallel(po.unordered());
                        default -> PipelineOptions.staged().withMaxOutputBytes(Long.MAX_VALUE / 4);
                    };
                    Result r;
                    if (k == 2) {
                        Path target = work.resolve("out-" + i + ".ndjson");
                        long ts = System.nanoTime();
                        TransformReport rep = Pipeline.run(e, plan, XmlSource.path(f), OutputTarget.path(target), o);
                        check(rep.committed(), "run " + i + " failed: " + rep.failure());
                        Hashing h = new Hashing(0);
                        try (var in = Files.newInputStream(target)) {
                            in.transferTo(h);
                        }
                        r = new Result(h.hex(), rep.recordsSeen(), rep.emitted(), h.n, (System.nanoTime() - ts) / 1e9, rep.managedHighWater(),
                                rep.execution());
                        seqSeconds = r.seconds;
                        Files.delete(target);
                        try (var ls = Files.list(work)) {
                            check(ls.findAny().isEmpty(), "run " + i + ": staging leftovers in " + work);
                        }
                    } else {
                        r = run(e, plan, XmlSource.path(f), o, k == 0 ? 256L << 10 : 0); // throttled ordered runs (1 ms per 256 KiB): backpressure
                        if (k == 1) {
                            parSeconds = parSeconds == 0 ? r.seconds : Math.min(parSeconds, r.seconds);
                        }
                    }
                    if (ref == null && k == 0) {
                        ref = r.digest;
                    }
                    check(r.seen == expectRecords, "stress run " + i + ": seen " + r.seen + " != " + expectRecords);
                    if (k != 1) {
                        check(r.digest.equals(ref), "stress run " + i + " digest differs");
                    }
                    if (k == 0) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("backpressure wait (\\d+) ms").matcher(r.execution);
                        check(m.find() && Long.parseLong(m.group(1)) > 0, "run " + i + ": throttled sink did not exert backpressure: " + r.execution);
                        creditWaitMs += Long.parseLong(m.group(1));
                    }
                    totalBytes += size;
                    totalRecords += r.seen;
                    line = String.format("%.1f s, managed=%d B [%s]", r.seconds, r.managed, r.execution);
                }
                Thread.sleep(50);
                long alive = Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().startsWith("xmlith-worker")).count();
                check(alive == 0, "run " + i + ": " + alive + " worker threads alive");
                System.gc();
                long heap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
                long fd = fds.getAsLong();
                fdMax = Math.max(fdMax, fd);
                if (i >= 4) {
                    heapMin = Math.min(heapMin, heap);
                    heapMax = Math.max(heapMax, heap);
                }
                out.add(String.format("stress %d %s: %s heapAfterGc=%d B fds=%d workersAlive=0", i, kind, line, heap, fd));
                System.out.println(out.get(out.size() - 1));
                i++;
            }
            dog.interrupt();
            Files.delete(work);
            long fdEnd = fds.getAsLong();
            check(fdEnd <= fd0 + 4, "file descriptors grew: " + fd0 + " -> " + fdEnd);
            out.add(String.format("stress total: %d runs (%d cancelled mid-run, max %d ms to return; %d cancels arrived after completion), %.1f min, %d bytes and %d records processed; every ordered and "
                    + "staged digest = first; records = generator in every completed run; worker threads 0 after every run; no "
                    + "deadlock; backpressure: coordinator backpressure wait %d ms over the throttled runs; heap after GC (runs >= 4) %d..%d B; fds start %d max %d end %d", i, cancels, maxCancelMs, lateCancels, (System.nanoTime() - t0) / 60e9,
                    totalBytes, totalRecords, creditWaitMs, heapMin, heapMax, fd0, fdMax, fdEnd));
        }
        out.forEach(System.out::println);
        if (a.length > 3 || mode.equals("stress")) {
            Files.write(Path.of(System.getProperty("largefile.out", "largefile-" + mode + ".txt")), out, StandardCharsets.UTF_8);
        } else {
            Files.write(Path.of(System.getProperty("largefile.out", "largefile-" + mode + ".txt")), out, StandardCharsets.UTF_8);
        }
    }

    static final class SplittableRandomHolder {
        final java.util.SplittableRandom r;

        SplittableRandomHolder(long seed) {
            r = new java.util.SplittableRandom(seed);
        }
    }

    static void check(boolean ok, String msg) {
        if (!ok) {
            throw new IllegalStateException(msg);
        }
    }
}
