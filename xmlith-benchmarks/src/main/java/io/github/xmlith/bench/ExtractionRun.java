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

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.XmlSource;
import io.github.xmlith.bench.bind.Model;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Record;
import io.github.xmlith.project.RecordReader;
import io.github.xmlith.testkit.FixtureGenerator;

/**
 * Qualification: large streaming extraction (P3 scale evidence). Generates a
 * deterministic C03 document of the requested size if absent (never committed), then streams it
 * from the file system once per run through the compiled 3-of-20 plan (NATIVE) or a streaming StAX
 * 3-of-20 consumer (same logic as the frozen {@link Projections#threeOfTwenty}) and prints time,
 * throughput, result, managed working-memory high-water, JVM peak heap and GC totals. Process RSS
 * is measured externally (tools/extract.sh).
 *
 * <p>Usage: {@code ExtractionRun <NATIVE|WOODSTOX|AALTO|JDK> <file> <bytes> <runs>}.
 */
public final class ExtractionRun {
    private ExtractionRun() {
    }

    public static void main(String[] args) throws Exception {
        String engine = args[0];
        Path file = Path.of(args[1]);
        long target = Long.parseLong(args[2]);
        int runs = Integer.parseInt(args[3]);
        if (!Files.exists(file)) {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            FixtureGenerator.Generated g = FixtureGenerator.generate(FixtureGenerator.Shape.C03_RECORDS, 304, target, tmp);
            Files.move(tmp, file);
            System.out.printf(Locale.ROOT, "generated,%s,bytes=%d,sha256=%s%n", file, g.bytes(), g.sha256());
        }
        long bytes = Files.size(file);
        // secure defaults cap input at 256 MiB (enforced:); a caller streaming
        // larger documents raises only maxInputBytes, every other limit stays at its secure default
        XmlEngine nativeEngine = XmlEngine.builder()
                .limits(io.github.xmlith.XmlLimits.secureDefaults().toBuilder().maxInputBytes(Math.max(bytes, 1L << 28)).build())
                .build();
        System.out.println("limits," + nativeEngine.limits());
        for (int i = 0; i < runs; i++) {
            long t0 = System.nanoTime();
            Projections.Result res;
            long managed = -1;
            long kernel = -1;
            long projection = -1;
            if (engine.equals("NATIVE")) {
                res = new Projections.Result();
                try (RecordReader r = NativeProjections.THREE.open(nativeEngine, XmlSource.path(file))) {
                    while (r.next()) {
                        Record rec = r.record();
                        BigDecimal amount = rec.getDecimal(1);
                        res.accepted++;
                        res.idHash = res.idHash * 31 + rec.getLong(0);
                        res.amountSum = res.amountSum.add(amount);
                        res.textHash = res.textHash * 31 + rec.getString(2).hashCode();
                    }
                    res.records = r.recordsScanned();
                    r.close();
                    managed = r.workingMemoryHighWater();
                    kernel = r.kernelMemoryHighWater();
                    projection = r.projectionMemoryHighWater();
                }
            } else {
                StaxEngine s = StaxEngine.valueOf(engine);
                XMLInputFactory f = s.newFactory();
                try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
                    res = staxThreeOfTwenty(f.createXMLStreamReader(in));
                }
            }
            double secs = (System.nanoTime() - t0) / 1e9;
            System.out.printf(Locale.ROOT, "extract,%s,run=%d,bytes=%d,seconds=%.3f,MiBps=%.1f,records=%d,accepted=%d,idHash=%d,amountSum=%s,"
                    + "textHash=%d,managedHighWaterBytes=%s,kernelHighWaterBytes=%s,projectionHighWaterBytes=%s%n", engine, i, bytes, secs,
                    bytes / 1048576.0 / secs, res.records, res.accepted, res.idHash, res.amountSum.toPlainString(), res.textHash,
                    managed < 0 ? "n/a" : Long.toString(managed), kernel < 0 ? "n/a" : Long.toString(kernel),
                    projection < 0 ? "n/a" : Long.toString(projection));
        }
        long peakHeap = 0;
        for (MemoryPoolMXBean mp : ManagementFactory.getMemoryPoolMXBeans()) {
            if (mp.getType() == MemoryType.HEAP && mp.getPeakUsage() != null) {
                peakHeap += mp.getPeakUsage().getUsed();
            }
        }
        long gcCount = 0;
        long gcMs = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += Math.max(0, gc.getCollectionCount());
            gcMs += Math.max(0, gc.getCollectionTime());
        }
        System.out.printf(Locale.ROOT, "extract-summary,%s,maxHeapBytes=%d,peakHeapBytes=%d,gcCount=%d,gcTimeMs=%d%n", engine,
                Runtime.getRuntime().maxMemory(), peakHeap, gcCount, gcMs);
    }

    /** Streaming copy of {@link Projections#threeOfTwenty} (the frozen consumer takes a byte[]). */
    static Projections.Result staxThreeOfTwenty(XMLStreamReader r) throws XMLStreamException {
        Projections.Result res = new Projections.Result();
        r.nextTag();
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            String currency = r.getAttributeValue(null, "currency");
            long id = 0;
            BigDecimal amount = null;
            boolean haveId = false;
            while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
                String ln = r.getLocalName();
                if (ln.equals("Id") && Model.NS.equals(r.getNamespaceURI())) {
                    id = Long.parseLong(r.getElementText());
                    haveId = true;
                } else if (ln.equals("Amount") && Model.NS.equals(r.getNamespaceURI())) {
                    amount = new BigDecimal(r.getElementText());
                } else {
                    int depth = 1;
                    while (depth > 0) {
                        int e = r.next();
                        if (e == XMLStreamConstants.START_ELEMENT) {
                            depth++;
                        } else if (e == XMLStreamConstants.END_ELEMENT) {
                            depth--;
                        }
                    }
                }
            }
            if (!haveId || amount == null || currency == null) {
                throw new XMLStreamException("required projected field missing");
            }
            res.records++;
            if (amount.compareTo(Projections.THRESHOLD) > 0) {
                res.accepted++;
                res.idHash = res.idHash * 31 + id;
                res.amountSum = res.amountSum.add(amount);
                res.textHash = res.textHash * 31 + currency.hashCode();
            }
        }
        while (r.hasNext()) {
            r.next();
        }
        r.close();
        return res;
    }
}
