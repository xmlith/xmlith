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
package io.github.xmlith.saxon;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Side-effect detectors for negative security tests: a local canary file with secret content and a counting local
 * HTTP server. A test passes only if the content never appears and the server is never contacted.
 */
public final class Canaries implements AutoCloseable {
    public static final String SECRET = "CANARY-SECRET-7f3a";

    public final Path file;
    public final String fileUri;
    public final AtomicInteger hits = new AtomicInteger();
    private final HttpServer http;
    public final String httpBase;

    public Canaries(Path dir) throws IOException {
        this.file = dir.resolve("canary.txt");
        Files.writeString(file, "<c>" + SECRET + "</c>");
        this.fileUri = file.toUri().toString();
        this.http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", ex -> {
            hits.incrementAndGet();
            byte[] b = ("<!ENTITY x '" + SECRET + "'><c>" + SECRET + "</c>").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        http.start();
        this.httpBase = "http://127.0.0.1:" + http.getAddress().getPort() + "/";
    }

    /** Asserts nothing leaked into {@code text} and nothing contacted the server. */
    public void assertUntouched(String... texts) {
        if (hits.get() != 0) {
            throw new AssertionError("local HTTP canary was contacted " + hits.get() + " time(s)");
        }
        for (String t : texts) {
            if (t != null && (t.contains(SECRET) || t.contains(file.toString()))) {
                throw new AssertionError("canary content or local path leaked: " + t);
            }
        }
    }

    @Override
    public void close() {
        http.stop(0);
    }

    public static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
