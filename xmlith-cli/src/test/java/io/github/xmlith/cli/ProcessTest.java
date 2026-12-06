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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Child-JVM tests of the real artifacts: the jar Maven built (Main-Class, Class-Path manifest), the POSIX launcher over
 * a lib directory, real process exit codes, stdout/stderr separation and SIGINT cleanup. The distribution is assembled
 * from the module's jar and its runtime classpath (reactor module class directories are packed into jars named as in
 * the manifest Class-Path). Windows launcher execution is NOT_RUN (no Windows host).
 */
class ProcessTest {
    @TempDir
    static Path home;
    @TempDir
    Path dir;
    static Path cliJar;

    @BeforeAll
    static void distribution() throws Exception {
        Path jar = Path.of(System.getProperty("xmlith.cli.jar", "target/xmlith-cli-" + Cli.version() + ".jar"));
        assertTrue(Files.isRegularFile(jar), "the real jar is built before the test phase: " + jar);
        Path lib = Files.createDirectories(home.resolve("lib"));
        cliJar = Files.copy(jar, lib.resolve(jar.getFileName()));
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        for (String e : cp.split(File.pathSeparator)) {
            Path p = Path.of(e);
            String module = module(p);
            if (module == null || module.equals("xmlith-cli")) {
                continue;
            }
            Path target = lib.resolve(module + "-" + Cli.version() + ".jar");
            if (Files.isDirectory(p)) {
                pack(p, target);
            } else if (!Files.exists(target)) {
                Files.copy(p, target);
            }
        }
        Path bin = Files.createDirectories(home.resolve("bin"));
        Path dist = Path.of(System.getProperty("xmlith.cli.dist.src", "src/main/dist")).resolve("bin");
        Files.copy(dist.resolve("xmlith"), bin.resolve("xmlith"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(dist.resolve("xmlith.cmd"), bin.resolve("xmlith.cmd"), StandardCopyOption.REPLACE_EXISTING);
        if (!System.getProperty("os.name").startsWith("Windows")) {
            Files.setPosixFilePermissions(bin.resolve("xmlith"), PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    /** The engine module a classpath entry belongs to (runtime dependencies of xmlith-cli are engine modules only). */
    private static String module(Path p) {
        String s = p.toString().replace('\\', '/');
        for (String m : List.of("xmlith-api", "xmlith-core", "xmlith-query", "xmlith-transform", "xmlith-validate", "xmlith-binding", "xmlith-pipeline", "xmlith-jaxp", "xmlith-cli")) {
            if (s.contains("/" + m + "/target/classes") || s.contains("/" + m + "-")) {
                if (!s.contains("test-classes") && !s.endsWith("-tests.jar")) {
                    return m;
                }
            }
        }
        return null;
    }

    private static void pack(Path classes, Path jar) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar)); Stream<Path> files = Files.walk(classes)) {
            for (Path f : files.filter(Files::isRegularFile).sorted().toList()) {
                out.putNextEntry(new JarEntry(classes.relativize(f).toString().replace('\\', '/')));
                Files.copy(f, out);
                out.closeEntry();
            }
        }
    }

    record Proc(int exit, String out, String err) {
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private static Proc exec(byte[] stdin, List<String> cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("JAVA_HOME", System.getProperty("java.home"));
        pb.environment().remove("JAVA_OPTS");
        Process p = pb.start();
        CompletableFuture<byte[]> out = CompletableFuture.supplyAsync(() -> readAll(p.getInputStream()));
        CompletableFuture<byte[]> err = CompletableFuture.supplyAsync(() -> readAll(p.getErrorStream()));
        try (OutputStream in = p.getOutputStream()) {
            in.write(stdin);
        }
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "process timed out: " + cmd);
        return new Proc(p.exitValue(), new String(out.get(), StandardCharsets.UTF_8), new String(err.get(), StandardCharsets.UTF_8));
    }

    private static byte[] readAll(InputStream in) {
        try {
            return in.readAllBytes();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static List<String> jarCmd(String... args) {
        List<String> c = new ArrayList<>(List.of(java(), "-jar", cliJar.toString()));
        c.addAll(List.of(args));
        return c;
    }

    private static List<String> launcherCmd(String... args) {
        List<String> c = new ArrayList<>(List.of("sh", home.resolve("bin").resolve("xmlith").toString()));
        c.addAll(List.of(args));
        return c;
    }

    @Test
    void realJarRunsByItsManifest() throws Exception {
        Proc v = exec(new byte[0], jarCmd("--version"));
        assertEquals(0, v.exit(), () -> v.err() + "\nlib: " + uncheckedListing(home.resolve("lib")));
        assertTrue(v.out().startsWith("xmlith " + Cli.version() + "\n"), v.out());
        assertEquals("", v.err());
        String doc = write(dir, "orders.xml", ORDERS).toString();
        Proc p = exec(new byte[0], jarCmd("select", "-q", "/orders/order/@id", "-i", doc));
        assertEquals(0, p.exit(), p.err());
        assertEquals("1\n2\n3\n", p.out());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void posixLauncherBuildsTheClasspathFromLib() throws Exception {
        String doc = write(dir, "orders.xml", ORDERS).toString();
        Proc p = exec(ORDERS.getBytes(StandardCharsets.UTF_8), launcherCmd("transform", "-i", "-", "--record", "/orders/order", "--required",
                "id:long=@id", "--to", "csv"));
        assertEquals(0, p.exit(), p.err());
        assertEquals("id\r\n1\r\n2\r\n3\r\n", p.out());
        assertEquals("", p.err());
        p = exec(new byte[0], launcherCmd("--help"));
        assertEquals(0, p.exit());
        assertTrue(p.out().contains("Commands:"));
        // an installation without lib/ is reported, not a Java stack trace
        ProcessBuilder pb = new ProcessBuilder("sh", home.resolve("bin").resolve("xmlith").toString(), "--version");
        pb.environment().put("XMLITH_HOME", dir.resolve("nowhere").toString());
        Process broken = pb.start();
        assertTrue(broken.waitFor(30, TimeUnit.SECONDS));
        assertEquals(5, broken.exitValue());
        assertTrue(new String(broken.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).contains("lib directory not found"));
        assertTrue(Files.exists(Path.of(doc)));
    }

    @Test
    void exitCodesAndStreamSeparationInARealProcess() throws Exception {
        String doc = write(dir, "orders.xml", ORDERS).toString();
        String bad = write(dir, "bad.xml", "<orders><order id='1'/><oops></orders>").toString();
        String xsl = write(dir, "t.xsl", "<x/>").toString();
        Proc p = exec(new byte[0], jarCmd("select", "-q", "/orders/order/@id", "-i", bad, "--format", "json"));
        assertEquals(1, p.exit());
        assertEquals("", p.out(), "no data on failure (STAGED)");
        for (String line : p.err().split("\n")) {
            assertTrue(CliTestSupport.MiniJson.parse(line) instanceof Map, line);
        }
        assertEquals(2, exec(new byte[0], jarCmd("select", "--nope")).exit());
        assertEquals(3, exec(new byte[0], jarCmd("inspect", "-i", dir.resolve("missing.xml").toString())).exit());
        assertEquals(4, exec(new byte[0], jarCmd("inspect", "-i", doc, "--max-depth", "1")).exit());
        Proc x = exec(new byte[0], jarCmd("transform", "--xslt", xsl, "-i", doc));
        assertEquals(1, x.exit(), "the JDK provider is wired: an invalid stylesheet is rejected input; " + x.err());
        assertFalse(x.err().contains("\tat "), "no stack trace");
        Proc s = exec(new byte[0], jarCmd("transform", "--xslt", xsl, "--provider", "saxon", "-i", doc));
        assertEquals(6, s.exit(), "xmlith-saxon is not in lib/: unavailable, never a fallback");
        assertTrue(s.err().contains("XSLT provider module not available"), s.err());
        assertFalse(s.err().contains("\tat "), "no stack trace");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @Timeout(120)
    void sigintCancelsCleansUpAndExits130() throws Exception {
        Path out = dir.resolve("out.ndjson");
        ProcessBuilder pb = new ProcessBuilder(launcherCmd("transform", "-i", "-", "-o", out.toString(), "--record", "/orders/order",
                "--required", "id:long=@id", "--format", "json"));
        pb.environment().put("JAVA_HOME", System.getProperty("java.home"));
        Process p = pb.start();
        CompletableFuture<byte[]> err = CompletableFuture.supplyAsync(() -> readAll(p.getErrorStream()));
        AtomicBoolean stop = new AtomicBoolean();
        Thread feeder = new Thread(() -> {
            try (OutputStream o = p.getOutputStream()) {
                o.write("<orders>".getBytes(StandardCharsets.UTF_8));
                for (long i = 1; !stop.get(); i++) {
                    o.write(("<order id=\"" + i + "\"/>\n").getBytes(StandardCharsets.UTF_8));
                    if (i % 100 == 0) {
                        o.flush();
                        Thread.sleep(2);
                    }
                }
            } catch (IOException | InterruptedException e) {
                // the process ended
            }
        });
        feeder.setDaemon(true);
        feeder.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (listing(dir).stream().noneMatch(n -> n.endsWith(".staging"))) {
            assertTrue(System.nanoTime() < deadline && p.isAlive(), "no staging file while running: " + listing(dir));
            Thread.sleep(10);
        }
        signal(p, "INT");
        int expected = 130;
        if (!p.waitFor(15, TimeUnit.SECONDS)) {
            // SIGINT is ignored when the test JVM was itself started with SIGINT ignored (a background job): the JVM then
            // installs no SIGINT handler. The same shutdown-hook cleanup path is verified with SIGTERM instead.
            System.out.println("ProcessTest: SIGINT ignored by this environment; verifying the shutdown-hook cleanup with SIGTERM");
            signal(p, "TERM");
            expected = 143;
            assertTrue(p.waitFor(30, TimeUnit.SECONDS), "process did not exit after SIGTERM");
        }
        stop.set(true);
        String stderr = new String(err.get(30, TimeUnit.SECONDS), StandardCharsets.UTF_8);
        assertEquals(expected, p.exitValue(), stderr);
        assertTrue(stderr.contains("\"code\":\"CANCELLED\""), stderr);
        assertFalse(Files.exists(out), "nothing published");
        assertEquals(List.of(), listing(dir), "staging file removed before the JVM exited");
    }

    private static List<String> uncheckedListing(Path d) {
        try {
            return listing(d);
        } catch (IOException e) {
            return List.of(e.toString());
        }
    }

    private static void signal(Process p, String sig) throws Exception {
        Process k = new ProcessBuilder("kill", "-" + sig, Long.toString(p.pid())).inheritIO().start();
        assertTrue(k.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, k.exitValue());
    }
}
