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
package io.github.xmlith.examples.docs;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import io.github.xmlith.XmlErrorCode;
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
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RunControl;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** Documentation example: the concurrency model (caller thread, managed workers, feeder, virtual threads). */
public final class ParallelExecutionExample {
    private ParallelExecutionExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static byte[] orders(int n, int seed) {
        StringBuilder b = new StringBuilder("<orders>");
        for (int i = 0; i < n; i++) {
            b.append("<o id='").append(seed * 1_000_000L + i).append("'><amount>").append(i % 1000).append(".25</amount></o>");
        }
        return b.append("</orders>").toString().getBytes(StandardCharsets.UTF_8);
    }

    static long liveWorkers() {
        return Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().startsWith("xmlith-worker-")).count();
    }

    // tag::shared[]
    // Immutable and thread-safe: create once, share everywhere.
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final TransformPlan ORDERS = Transform.records("/orders/o", Namespaces.none())
            .required("id", "@id", FieldType.LONG)
            .field("amount", "amount", FieldType.DECIMAL)
            .toNdjson();
    // end::shared[]

    static void sequentialAndParallel() {
        byte[] document = orders(50_000, 1);
        // tag::sequential[]
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformReport report = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
                OutputTarget.stream(out), PipelineOptions.staged()); // runs on the calling thread
        // report.execution() == "sequential"
        // end::sequential[]
        check(report.committed() && "sequential".equals(report.execution()), "sequential: " + report.execution());

        // tag::parallel[]
        ByteArrayOutputStream parallelOut = new ByteArrayOutputStream();
        TransformReport parallel = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
                OutputTarget.stream(parallelOut),
                PipelineOptions.staged().parallel(ParallelOptions.workers(4)));
        if (!parallel.committed()) {
            throw parallel.failure();
        }
        // parallel.execution() describes the parallel configuration that ran;
        // the ordered output is byte-for-byte the sequential output
        // end::parallel[]
        check(parallel.execution().startsWith("parallel"), "parallel ran: " + parallel.execution());
        check(Arrays.equals(out.toByteArray(), parallelOut.toByteArray()), "ordered output equals sequential output");
        check(liveWorkers() == 0, "every worker joined before the call returned");

        // tag::tuning[]
        ParallelOptions tuned = ParallelOptions.workers(4)
                .unordered()                          // completion order; each record still exactly once
                .withBatch(512, 512 * 1024)           // records / bytes per dispatched batch
                .withCredits(16L << 20)               // in-flight record and result bytes
                .withMemory(32L << 20, 512L << 20);   // per-worker memory, whole-execution budget
        // end::tuning[]
        ByteArrayOutputStream unordered = new ByteArrayOutputStream();
        TransformReport u = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document), OutputTarget.stream(unordered),
                PipelineOptions.staged().parallel(tuned));
        check(u.committed() && u.emitted() == 50_000, "unordered run: " + u.execution());
        List<String> a = new ArrayList<>(Arrays.asList(out.toString(StandardCharsets.UTF_8).split("\n")));
        List<String> b = new ArrayList<>(Arrays.asList(unordered.toString(StandardCharsets.UTF_8).split("\n")));
        a.sort(null);
        b.sort(null);
        check(a.equals(b), "unordered output has the same records");

        // tag::fallback[]
        byte[] latin1 = "<?xml version='1.0' encoding='ISO-8859-1'?><orders><o id='1'><amount>1.00</amount></o></orders>"
                .getBytes(StandardCharsets.ISO_8859_1);
        TransformReport fallback = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(latin1),
                OutputTarget.stream(new ByteArrayOutputStream()),
                PipelineOptions.staged().parallel(ParallelOptions.workers(4)));
        // fallback.execution() == "sequential (fallback: transcoded (non-UTF-8) input)"
        // end::fallback[]
        check(fallback.committed() && "sequential (fallback: transcoded (non-UTF-8) input)".equals(fallback.execution()),
                "fallback: " + fallback.execution());
    }

    static void cancellation() {
        byte[] document = orders(50_000, 2);
        // tag::cancel[]
        RunControl control = new RunControl();          // thread-safe: cancel() from any thread
        OutputStream slowConsumer = new FilterOutputStream(new ByteArrayOutputStream()) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                control.cancel();                       // e.g. the client went away
                super.write(b, off, len);
            }
        };
        TransformReport cancelled = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
                OutputTarget.stream(slowConsumer),
                PipelineOptions.provisional().parallel(ParallelOptions.workers(4)).withControl(control));
        // cancelled.status() == FAILED, cancelled.failure().code() == XmlErrorCode.CANCELLED;
        // every worker has been joined when run(...) returns
        // end::cancel[]
        check(!cancelled.committed() && cancelled.failure().code() == XmlErrorCode.CANCELLED, "cancelled: " + cancelled.failure());
        check(liveWorkers() == 0, "no worker left after cancellation");
    }

    static void feeder() {
        byte[] xml = orders(2_000, 3);
        // tag::feeder[]
        int pos = 0;
        int elements = 0;
        try (AsyncXmlFeeder feeder = ENGINE.openAsync()) {
            boolean done = false;
            while (!done) {
                switch (feeder.poll()) {
                    case EVENT -> {
                        if (feeder.cursor().event() == XmlEvent.START_ELEMENT) {
                            elements++;
                        }
                    }
                    case NEED_INPUT -> {
                        if (pos == xml.length) {
                            feeder.endOfInput();
                        } else {                 // bytes arrive in arbitrary chunks, e.g. from a network callback
                            int chunk = Math.min(37, xml.length - pos);
                            pos += feeder.feed(xml, pos, chunk); // copies the accepted bytes
                        }
                    }
                    case END -> done = true;
                    case ERROR -> throw feeder.failure();
                }
            }
        }
        // end::feeder[]
        check(elements == 4_001, "elements " + elements);
    }

    static void virtualThreads() throws Exception {
        // tag::virtual-threads[]
        long total = 0;
        Semaphore inFlight = new Semaphore(8);            // the application bounds its own concurrency
        List<Future<Long>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 64; i++) {
                byte[] document = orders(500, i);
                results.add(executor.submit(() -> {
                    inFlight.acquire();
                    try {                                 // an ordinary, sequential Xmlith call per task
                        TransformReport r = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
                                OutputTarget.stream(new ByteArrayOutputStream()), PipelineOptions.staged());
                        if (!r.committed()) {
                            throw r.failure();
                        }
                        return r.emitted();
                    } finally {
                        inFlight.release();
                    }
                }));
            }
            for (Future<Long> f : results) {
                total += f.get();                         // a task's failure surfaces here
            }
        }
        // end::virtual-threads[]
        check(total == 64 * 500, "records " + total);
    }

    static void limits() {
        byte[] document = orders(1_000, 4);
        // tag::limits[]
        XmlEngine bounded = XmlEngine.builder()
                .limits(XmlLimits.secureDefaults().toBuilder()
                        .maxInputBytes(64L << 20)           // per document
                        .maxWorkingMemoryBytes(16L << 20)   // per parser (each worker has its own)
                        .build())
                .build();
        TransformReport r = Pipeline.run(bounded, ORDERS, XmlSource.bytes(document),
                OutputTarget.stream(new ByteArrayOutputStream()),
                PipelineOptions.staged()
                        .withMaxOutputBytes(256L << 20)     // engine-written output of this run
                        .parallel(ParallelOptions.workers(2).withMemory(16L << 20, 256L << 20)));
        // end::limits[]
        check(r.committed() && r.emitted() == 1_000, "bounded run: " + r.failure());
    }

    public static void main(String[] args) throws Exception {
        sequentialAndParallel();
        cancellation();
        feeder();
        virtualThreads();
        limits();
        System.out.println("ParallelExecutionExample OK");
    }
}
