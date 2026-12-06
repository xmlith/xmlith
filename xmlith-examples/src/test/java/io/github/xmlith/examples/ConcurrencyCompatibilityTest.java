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
package io.github.xmlith.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.XmlSession;
import io.github.xmlith.examples.model.Book;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.IndexSource;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.query.XmlIndex;
import io.github.xmlith.transform.JsonOptions;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RunControl;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.binding.ValidatingBinder;

/**
 * Concurrency amendment: the public APIs invoked from virtual threads and from platform pools. Shared:
 * only objects documented immutable/thread-safe ({@code XmlEngine}, {@code TransformPlan}, {@code QueryPlan},
 * {@code RecordSchema}, {@code ValidatingBinder}, {@code BatchSchema}). Per task: cursors, sessions, writers, indexes,
 * sinks and run controls. Every task's output must equal the single-threaded reference. Worker threads, heap and carrier
 * pinning are observed (JFR {@code jdk.VirtualThreadPinned}); observations are evidence, not a performance gate.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@org.junit.jupiter.api.Timeout(value = 10, unit = TimeUnit.MINUTES)
class ConcurrencyCompatibilityTest {
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final TransformPlan NDJSON = Transform.records("/feed/r", Namespaces.none()).required("id", "@id", FieldType.LONG)
            .field("v", "v", FieldType.LONG).toNdjson();
    static final TransformPlan JSON = Transform.records("/feed/r", Namespaces.none()).required("id", "@id", FieldType.LONG)
            .field("v", "v", FieldType.LONG).toJson(JsonOptions.jsonArray());
    static final TransformPlan TYPED = Transform.records("/feed/r", Namespaces.none()).required("id", "@id", FieldType.LONG)
            .field("v", "v", FieldType.LONG).toSink();
    static final TransformPlan XML_RECORDS = Transform.records("/feed/r", Namespaces.none()).required("id", "@id", FieldType.LONG)
            .field("v", "v", FieldType.LONG).toXml(io.github.xmlith.transform.XmlRecordOptions.of("out", "rec"));
    static final BatchSchema SCHEMA = TypedMapping.of(TYPED).build();
    static final QueryPlan QUERY = Query.compile("/feed/r/v", Namespaces.none());
    static final ValidatingBinder BINDER = ValidatingBinder.of(ENGINE, CodecRegistry.load(ConcurrencyCompatibilityTest.class.getClassLoader()),
            RecordSchema.compile(SchemaSource.bytes(Ex03ValidateAndBind.XSD.getBytes(StandardCharsets.UTF_8), "book.xsd")));
    final List<String> evidence = new ArrayList<>();
    Recording jfr;
    Path jfrFile;

    static byte[] doc(int records, int seed) {
        StringBuilder b = new StringBuilder("<feed>\n");
        for (int i = 0; i < records; i++) {
            b.append("  <r id='").append(seed * 1_000_000L + i).append("'><v>").append((i * 7L + seed) % 1000).append("</v></r>\n");
        }
        return b.append("</feed>\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    static String sha(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** One application job: parse, write, query, NDJSON, JSON, typed batch, validated binding - all owned by the task. */
    static String job(byte[] xml, Path dir, XmlSession session) throws Exception {
        StringBuilder r = new StringBuilder();
        ByteArrayOutputStream echo = new ByteArrayOutputStream();
        int starts = 0;
        try (XmlCursor c = session != null ? session.open(XmlSource.bytes(xml)) : ENGINE.open(XmlSource.bytes(xml));
                XmlWriter w = ENGINE.newWriter(echo, XmlWriterOptions.defaults(), false)) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                switch (e) {
                    case START_ELEMENT -> {
                        starts++;
                        w.writeStartElement(c.localName());
                        for (int a = 0; a < c.attributeCount(); a++) {
                            w.writeAttribute(c.attributeLocalName(a), c.attributeValue(a).asString());
                        }
                    }
                    case END_ELEMENT -> w.writeEndElement();
                    case TEXT -> w.writeText(c.text());
                    default -> {
                    }
                }
            }
            w.writeEndDocument();
        }
        r.append("starts=").append(starts).append(" echo=").append(sha(echo.toByteArray()));
        long[] q = new long[2];
        try (XmlIndex ix = XmlIndex.build(ENGINE, IndexSource.copyOf(xml))) {
            QUERY.run(ix, Bindings.none(), v -> {
                q[0]++;
                q[1] += Long.parseLong(new String(v.utf8Array(), v.utf8Offset(), v.utf8Length(), StandardCharsets.US_ASCII));
            });
        }
        r.append(" query=").append(q[0]).append('/').append(q[1]);
        for (TransformPlan p : List.of(NDJSON, JSON, XML_RECORDS)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            TransformReport t = Pipeline.run(ENGINE, p, XmlSource.bytes(xml), OutputTarget.stream(out), PipelineOptions.staged());
            assertTrue(t.committed(), String.valueOf(t.failure()));
            r.append(' ').append(p == NDJSON ? "ndjson=" : p == JSON ? "json=" : "xml=").append(sha(out.toByteArray()));
        }
        Path typed = dir.resolve("typed-" + Thread.currentThread().threadId() + "-" + System.nanoTime() + ".bin");
        var tr = Pipeline.runTyped(ENGINE, TYPED, XmlSource.bytes(xml), SCHEMA, ReferenceTypedSink.file(typed), PipelineOptions.staged(),
                TypedOptions.defaults());
        assertTrue(tr.committed(), String.valueOf(tr));
        r.append(" typed=").append(sha(Files.readAllBytes(typed)));
        Files.delete(typed);
        Book book = BINDER.read(XmlSource.bytes(("<book id='" + starts + "'><title>T</title><price>1.25</price></book>")
                .getBytes(StandardCharsets.UTF_8)), Book.class);
        r.append(" book=").append(book);
        return r.toString();
    }

    static int liveWorkers() {
        int n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getName().startsWith("xmlith-worker-") && t.isAlive()) {
                n++;
            }
        }
        return n;
    }

    static long heapAfterGc() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(30);
        }
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    @BeforeAll
    void startPinningRecording() throws Exception {
        jfrFile = Files.createTempFile("vt-pinning", ".jfr");
        jfr = new Recording();
        jfr.enable("jdk.VirtualThreadPinned").withThreshold(java.time.Duration.ofMillis(1)).withStackTrace();
        jfr.start();
    }

    @AfterAll
    void reportPinningAndEvidence() throws Exception {
        jfr.stop();
        jfr.dump(jfrFile);
        jfr.close();
        Map<String, Integer> byFrame = new TreeMap<>();
        int total = 0;
        for (RecordedEvent e : RecordingFile.readAllEvents(jfrFile)) {
            if (!e.getEventType().getName().equals("jdk.VirtualThreadPinned")) {
                continue; // the recording also holds JUnit's own test-execution events
            }
            total++;
            String top = null;
            List<String> first = new ArrayList<>();
            if (e.getStackTrace() != null) {
                for (RecordedFrame f : e.getStackTrace().getFrames()) {
                    String t = f.getMethod().getType().getName();
                    if (first.size() < 3) {
                        first.add(t.substring(t.lastIndexOf('.') + 1) + "." + f.getMethod().getName());
                    }
                    if (top == null && t.startsWith("io.github.xmlith.") && !t.startsWith("io.github.xmlith.examples.")) {
                        top = "Xmlith " + t.substring(t.lastIndexOf('.') + 1) + "." + f.getMethod().getName();
                    }
                }
            }
            StringBuilder extra = new StringBuilder();
            for (var v : e.getFields()) {
                if (!List.of("startTime", "duration", "eventThread", "stackTrace").contains(v.getName())) {
                    extra.append(' ').append(v.getName()).append('=').append(java.util.Objects.toString((Object) e.getValue(v.getName())).replace('\n', ' '));
                }
            }
            top = (top != null ? top : "no Xmlith frame " + first) + " [" + e.getDuration().toMillis() + " ms, thread "
                    + (e.getThread() == null ? "?" : e.getThread().getJavaName()) + extra + "]";
            byFrame.merge(top, 1, Integer::sum);
        }
        Files.delete(jfrFile);
        evidence.add("jdk.VirtualThreadPinned (>= 1 ms) on Java " + Runtime.version().feature() + ": " + total + " events " + byFrame);
        Path out = Path.of(System.getProperty("user.dir"), "target", "concurrency-jdk" + Runtime.version().feature() + ".txt");
        Files.createDirectories(out.getParent());
        Files.write(out, evidence);
        evidence.forEach(l -> System.out.println("EVIDENCE " + l));
    }

    List<String> runAll(ExecutorService ex, List<Callable<String>> tasks) throws Exception {
        List<Future<String>> fs = new ArrayList<>();
        for (Callable<String> t : tasks) {
            fs.add(ex.submit(t));
        }
        List<String> out = new ArrayList<>();
        for (Future<String> f : fs) {
            out.add(f.get(5, TimeUnit.MINUTES)); // a task failure propagates here (ExecutionException)
        }
        return out;
    }

    /** 9.4: independent documents on virtual threads and on a platform pool, shared immutable configuration. */
    @Test
    void independentDocumentsOnVirtualAndPlatformThreads(@TempDir Path dir) throws Exception {
        long heap0 = heapAfterGc();
        int threads0 = Thread.activeCount();
        for (int n : new int[] {8, 32, 128}) {
            List<byte[]> docs = new ArrayList<>();
            List<String> ref = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                docs.add(doc(500, i));
            }
            long t0 = System.nanoTime();
            for (byte[] d : docs) {
                ref.add(job(d, dir, null)); // platform thread, sequential: the reference
            }
            long seq = System.nanoTime() - t0;
            List<Callable<String>> tasks = new ArrayList<>();
            for (byte[] d : docs) {
                tasks.add(() -> job(d, dir, null));
            }
            long t1 = System.nanoTime();
            List<String> vt;
            try (ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor()) {
                vt = runAll(ex, tasks);
            }
            long tv = System.nanoTime() - t1;
            long t2 = System.nanoTime();
            List<String> pt;
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                pt = runAll(pool, tasks);
            } finally {
                pool.shutdown();
                assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
            }
            long tp = System.nanoTime() - t2;
            assertEquals(ref, vt, n + " tasks on virtual threads");
            assertEquals(ref, pt, n + " tasks on 8 platform threads");
            evidence.add(String.format("independent jobs n=%d (500 records each, 7 operations): outputs equal to the sequential reference; "
                    + "wall ms sequential %.0f, virtual-thread-per-task %.0f, fixed pool(8) %.0f", n, seq / 1e6, tv / 1e6, tp / 1e6));
        }
        assertEquals(0, liveWorkers());
        long heap1 = heapAfterGc();
        assertTrue(heap1 - heap0 < 64L << 20, "heap after GC grew " + (heap1 - heap0));
        evidence.add("independent jobs: heap after GC " + (heap0 >> 20) + " -> " + (heap1 >> 20) + " MiB; active threads " + threads0 + " -> "
                + Thread.activeCount());
    }

    /** One reusable session per virtual thread (single owner), reused across documents. */
    @Test
    void oneReusableSessionPerVirtualThread(@TempDir Path dir) throws Exception {
        List<byte[]> docs = new ArrayList<>();
        List<String> ref = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            docs.add(doc(200, 100 + i));
            ref.add(job(docs.get(i), dir, null));
        }
        List<Callable<String>> tasks = new ArrayList<>();
        for (int t = 0; t < 32; t++) {
            tasks.add(() -> {
                XmlSession s = ENGINE.newSession();
                List<String> out = new ArrayList<>();
                for (byte[] d : docs) {
                    out.add(job(d, dir, s));
                }
                return String.join("|", out);
            });
        }
        List<String> got;
        try (ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor()) {
            got = runAll(ex, tasks);
        }
        for (String g : got) {
            assertEquals(String.join("|", ref), g);
        }
        evidence.add("32 virtual threads x 10 documents, one reusable XmlSession per thread: every output equal");
    }

    /** 9.7: Xmlith-managed parallel execution invoked from virtual threads, incl. a slow consumer (backpressure). */
    @Test
    void parallelExecutionFromVirtualThreads() throws Exception {
        byte[] big = doc(20_000, 7);
        ByteArrayOutputStream seq = new ByteArrayOutputStream();
        assertTrue(Pipeline.run(ENGINE, NDJSON, XmlSource.bytes(big), OutputTarget.stream(seq), PipelineOptions.provisional()).committed());
        AtomicInteger peakWorkers = new AtomicInteger();
        List<String> backpressure = java.util.Collections.synchronizedList(new ArrayList<>());
        Thread sampler = Thread.ofPlatform().daemon().start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                peakWorkers.accumulateAndGet(liveWorkers(), Math::max);
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        List<Callable<String>> tasks = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            boolean slow = t % 4 == 0;
            tasks.add(() -> {
                ByteArrayOutputStream par = new ByteArrayOutputStream();
                OutputStream out = !slow ? par : new OutputStream() { // a slow consumer: 1 ms per 64 KiB
                    long n;

                    @Override
                    public void write(int b) {
                        write(new byte[] {(byte) b}, 0, 1);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) {
                        par.write(b, off, len);
                        if ((n += len) >= 65536) {
                            n = 0;
                            try {
                                Thread.sleep(1);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    }
                };
                // slow consumers run with 64 KiB of credits and 16 KiB batches, so the coordinator (this virtual thread) must wait
                ParallelOptions po = slow ? new ParallelOptions(4, true, 64, 16 * 1024, 64 * 1024, 32L << 20, 1L << 30) : ParallelOptions.workers(4);
                TransformReport r = Pipeline.run(ENGINE, NDJSON, XmlSource.bytes(big), OutputTarget.stream(out), PipelineOptions.provisional()
                        .parallel(po));
                assertTrue(r.committed(), String.valueOf(r.failure()));
                if (slow) {
                    var m = java.util.regex.Pattern.compile("credit high-water (\\d+) B.*backpressure wait (\\d+) ms").matcher(r.execution());
                    assertTrue(m.find(), r.execution());
                    assertTrue(Long.parseLong(m.group(2)) > 0, "the coordinator waited for credits: " + r.execution());
                    backpressure.add("credit high-water " + m.group(1) + " B of 65536, coordinator waited " + m.group(2) + " ms");
                }
                return sha(par.toByteArray()) + (Thread.currentThread().isVirtual() ? "" : " NOT VIRTUAL");
            });
        }
        List<String> got;
        try (ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor()) {
            got = runAll(ex, tasks);
        } finally {
            sampler.interrupt();
            sampler.join();
        }
        for (String g : got) {
            assertEquals(sha(seq.toByteArray()), g);
        }
        assertTrue(peakWorkers.get() <= 8 * 4, "peak workers " + peakWorkers.get());
        assertEquals(0, liveWorkers(), "every worker joined");
        evidence.add("parallel execution (workers=4) from 8 virtual threads, 2 with a slow consumer: output = sequential; peak live "
                + "workers " + peakWorkers.get() + " (bound 32); 0 after; slow consumers with 64 KiB credits: " + backpressure);
    }

    /** Cancellation and failure propagation of parallel runs invoked from virtual threads; workers cleaned up. */
    @Test
    void cancellationAndFailureFromVirtualThreads() throws Exception {
        byte[] big = doc(50_000, 9);
        String bad = new String(doc(20_000, 3), StandardCharsets.UTF_8).replace("<r id='3010000'>", "<r id='3010000'><v>1</w>");
        XmlErrorCode expected;
        try {
            TransformReport s = Pipeline.run(ENGINE, NDJSON, XmlSource.bytes(bad.getBytes(StandardCharsets.UTF_8)),
                    OutputTarget.stream(OutputStream.nullOutputStream()), PipelineOptions.provisional());
            expected = s.failure() == null ? null : s.failure().code();
        } catch (XmlException e) {
            expected = e.code();
        }
        assertNotNull(expected, "the malformed document fails sequentially");
        XmlErrorCode seqCode = expected;
        List<Callable<String>> tasks = new ArrayList<>();
        AtomicLong cancelledRuns = new AtomicLong();
        for (int t = 0; t < 16; t++) {
            boolean cancel = t % 2 == 0;
            tasks.add(() -> {
                RunControl control = new RunControl();
                OutputStream out = new OutputStream() {
                    long n;

                    @Override
                    public void write(int b) {
                        write(new byte[] {(byte) b}, 0, 1);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) {
                        if (cancel && (n += len) > 100_000) {
                            control.cancel(); // requested from the consuming side while workers run
                        }
                    }
                };
                byte[] in = cancel ? big : bad.getBytes(StandardCharsets.UTF_8);
                XmlErrorCode code;
                try {
                    TransformReport r = Pipeline.run(ENGINE, NDJSON, XmlSource.bytes(in), OutputTarget.stream(out), PipelineOptions.provisional()
                            .parallel(ParallelOptions.workers(4)).withControl(control));
                    code = r.failure() == null ? null : r.failure().code();
                } catch (XmlException e) {
                    code = e.code();
                }
                if (cancel) {
                    cancelledRuns.incrementAndGet();
                }
                return (cancel ? "cancel:" : "fail:") + code;
            });
        }
        List<String> got;
        try (ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor()) {
            got = runAll(ex, tasks);
        }
        for (String g : got) {
            assertEquals(g.startsWith("cancel:") ? "cancel:CANCELLED" : "fail:" + seqCode, g);
        }
        assertEquals(0, liveWorkers(), "no worker survives a cancelled or failed run");
        evidence.add("16 parallel runs from virtual threads: 8 cancelled by the consumer -> CANCELLED, 8 malformed -> " + seqCode
                + " (= sequential); 0 live workers after");
    }

    /** Objects documented thread-safe, shared by 32 virtual threads: one built XmlIndex, one provider document. */
    @Test
    void sharedIndexAndProviderObjectsAcrossVirtualThreads() throws Exception {
        byte[] xml = doc(2000, 11);
        long[] ref = new long[2];
        try (XmlIndex ix = XmlIndex.build(ENGINE, IndexSource.copyOf(xml))) {
            QUERY.run(ix, Bindings.none(), v -> {
                ref[0]++;
                ref[1] += Long.parseLong(new String(v.utf8Array(), v.utf8Offset(), v.utf8Length(), StandardCharsets.US_ASCII));
            });
            io.github.xmlith.jaxp.XmlProvider jdk = io.github.xmlith.jaxp.JdkProvider.create(io.github.xmlith.jaxp.ProviderPolicy.secureDefaults());
            io.github.xmlith.jaxp.ProviderDocument pdoc = jdk.load(XmlSource.bytes(xml));
            io.github.xmlith.jaxp.CompiledXPath sum = jdk.compileXPath("sum(/feed/r/v)", io.github.xmlith.jaxp.XPathOptions.none());
            io.github.xmlith.jaxp.CompiledStylesheet count = jdk.compileStylesheet(XmlSource.bytes(("<xsl:stylesheet version='1.0' "
                    + "xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:output method='text'/><xsl:template match='/'>"
                    + "<xsl:value-of select='count(//r)'/></xsl:template></xsl:stylesheet>").getBytes(StandardCharsets.UTF_8)));
            double sumRef = sum.evaluateNumber(pdoc, io.github.xmlith.jaxp.Params.none());
            List<Callable<String>> tasks = new ArrayList<>();
            for (int t = 0; t < 32; t++) {
                tasks.add(() -> {
                    long[] q = new long[2];
                    QUERY.run(ix, Bindings.none(), v -> { // the same index, concurrently
                        q[0]++;
                        q[1] += Long.parseLong(new String(v.utf8Array(), v.utf8Offset(), v.utf8Length(), StandardCharsets.US_ASCII));
                    });
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    count.transform(pdoc, io.github.xmlith.jaxp.Params.none(), io.github.xmlith.jaxp.OutputTarget.stream(out));
                    return q[0] + "/" + q[1] + " sum=" + sum.evaluateNumber(pdoc, io.github.xmlith.jaxp.Params.none()) + " count="
                            + out.toString(StandardCharsets.UTF_8);
                });
            }
            List<String> got;
            try (ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor()) {
                got = runAll(ex, tasks);
            }
            for (String g : got) {
                assertEquals(ref[0] + "/" + ref[1] + " sum=" + sumRef + " count=2000", g);
            }
        }
        evidence.add("32 virtual threads sharing one XmlIndex (queries) and one JDK provider document (compiled XPath + compiled "
                + "stylesheet): every result equal");
    }
}
