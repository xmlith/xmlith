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
package io.github.xmlith.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.cli.CliTestSupport.ORDERS;
import static io.github.xmlith.cli.CliTestSupport.listing;
import static io.github.xmlith.cli.CliTestSupport.write;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Authoritative cancellation cleanup tests (in-process, deterministic): the CLI is cancelled through the same
 * {@link Cancellation} the SIGINT hook uses, mid-run, with a staged output file present; the run must end with exit
 * 130, publish nothing and leave no staging file.
 */
class CancellationTest {
    @TempDir
    Path dir;

    /** Feeds an endless stream of records into a pipe until stopped. */
    static final class Feeder implements Runnable {
        final PipedOutputStream out;
        final AtomicBoolean stop = new AtomicBoolean();

        Feeder(PipedInputStream in) throws IOException {
            this.out = new PipedOutputStream(in);
        }

        @Override
        public void run() {
            try (OutputStream o = out) {
                o.write("<orders>".getBytes(StandardCharsets.UTF_8));
                for (long i = 1; !stop.get(); i++) {
                    o.write(("<order id=\"" + i + "\"><amount>1.00</amount></order>\n").getBytes(StandardCharsets.UTF_8));
                    if (i % 50 == 0) {
                        o.flush();
                        Thread.sleep(2);
                    }
                }
            } catch (IOException | InterruptedException e) {
                // reader gone: the run ended
            }
        }
    }

    private CliTestSupport.Result cancelMidRun(Path watchDir, boolean waitForStaging, String... argv) throws Exception {
        PipedInputStream in = new PipedInputStream(1 << 16);
        Feeder feeder = new Feeder(in);
        Thread t = new Thread(feeder, "feeder");
        t.setDaemon(true);
        t.start();
        Cancellation c = new Cancellation();
        CompletableFuture<CliTestSupport.Result> run = CompletableFuture.supplyAsync(() -> CliTestSupport.run(new Cli(), in, c, argv));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        if (waitForStaging) {
            while (listing(watchDir).stream().noneMatch(n -> n.endsWith(".staging"))) {
                assertTrue(System.nanoTime() < deadline, "no staging file appeared: " + listing(watchDir));
                assertFalse(run.isDone(), () -> "run ended early: " + run.join().err());
                Thread.sleep(5);
            }
        } else {
            Thread.sleep(200);
        }
        assertFalse(run.isDone(), "the run is still in progress when cancelled");
        c.cancel();
        CliTestSupport.Result r = run.get(20, TimeUnit.SECONDS);
        feeder.stop.set(true);
        in.close();
        return r;
    }

    @Test
    @Timeout(60)
    void transformCancelledMidRunPublishesNothingAndCleansUp() throws Exception {
        Path out = dir.resolve("out.ndjson");
        CliTestSupport.Result r = cancelMidRun(dir, true, "transform", "-i", "-", "-o", out.toString(), "--record", "/orders/order",
                "--required", "id:long=@id", "--field", "amount:decimal=amount", "--format", "json").expect(130);
        assertEquals("CANCELLED", r.jsonOfType("error").get("code"));
        assertEquals("CANCELLED", r.jsonOfType("error").get("exitName"));
        assertFalse(Files.exists(out));
        assertEquals(List.of(), listing(dir), "staging file discarded");
    }

    @Test
    @Timeout(60)
    void selectCancelledMidRunPublishesNothingAndCleansUp() throws Exception {
        Path out = dir.resolve("ids.txt");
        CliTestSupport.Result r = cancelMidRun(dir, true, "select", "-q", "/orders/order/@id", "-i", "-", "-o", out.toString()).expect(130);
        assertTrue(r.err().contains("CANCELLED"), r.err());
        assertFalse(Files.exists(out));
        assertEquals(List.of(), listing(dir));
    }

    @Test
    @Timeout(60)
    void validateAndInspectCancelledMidRun() throws Exception {
        String xsd = write(dir, "o.xsd", CliTestSupport.ORDERS_XSD).toString();
        Path empty = Files.createDirectory(dir.resolve("empty"));
        CliTestSupport.Result r = cancelMidRun(empty, false, "validate", "--schema", xsd, "-i", "-").expect(130);
        assertEquals("", r.out());
        r = cancelMidRun(empty, false, "inspect", "-i", "-").expect(130);
        assertEquals("", r.out(), "no facts for a cancelled run");
    }

    @Test
    void cancellationBeforeTheCommitPointPublishesNothing() throws Exception {
        String doc = write(dir, "orders.xml", ORDERS).toString();
        Path out = dir.resolve("o.ndjson");
        Cancellation c = new Cancellation();
        c.cancel();
        CliTestSupport.Result r = CliTestSupport.run(new Cli(), new ByteArrayInputStream(new byte[0]), c, "transform", "-i", doc, "-o",
                out.toString(), "--record", "/orders/order", "--required", "id:long=@id").expect(130);
        assertTrue(r.err().contains("CANCELLED"));
        assertFalse(Files.exists(out));
        assertEquals(List.of("orders.xml"), listing(dir));
        // usage errors stay usage errors even when cancelled
        assertEquals(2, CliTestSupport.run(new Cli(), new ByteArrayInputStream(new byte[0]), c, "transform", "--bogus").exit());
    }

    @Test
    void hookWaitsForCleanupThenReturns() throws Exception {
        Cancellation c = new Cancellation();
        List<String> order = new ArrayList<>();
        Thread worker = new Thread(() -> {
            while (!c.cancelled()) {
                Thread.onSpinWait();
            }
            synchronized (order) {
                order.add("cleanup");
            }
            c.markFinished();
        });
        worker.start();
        c.cancel();
        assertTrue(c.awaitFinished(10_000));
        synchronized (order) {
            order.add("hook-returns");
        }
        assertEquals(List.of("cleanup", "hook-returns"), order);
        assertTrue(c.isFinished());
    }
}
