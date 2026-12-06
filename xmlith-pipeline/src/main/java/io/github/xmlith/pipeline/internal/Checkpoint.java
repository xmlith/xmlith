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
package io.github.xmlith.pipeline.internal;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/**
 * Versioned, bounded checkpoint manifest of a BATCH run: one flat JSON object of strings and integers,
 * at most 64 KiB, with a SHA-256 checksum over its canonical body (the text before {@code ,"checksum":...}). Written
 * atomically: private temporary file, fsync, atomic rename, directory fsync. No Java serialization; the reader is a
 * strict parser that rejects anything else. The checksum detects corruption and torn writes, not tampering.
 */
public final class Checkpoint {
    public static final String FILE = "checkpoint.json";
    static final String FORMAT = "xmlengine-checkpoint";
    static final int VERSION = 3; // 2: canonical identity encoding, committedBytes; 3: committedRecords = destination rows,
    // committedCandidates = segmented output records; version 2 is rejected (its committedRecords counted candidates)
    static final int MAX_BYTES = 64 * 1024;

    /** Test hook: called with a crash-point name (process-kill and failure-injection tests). */
    public static volatile Consumer<String> crashHook;

    public static void point(String name) {
        Consumer<String> h = crashHook;
        if (h != null) {
            h.accept(name);
        }
    }

    /** The fields, in canonical order. */
    public final Map<String, String> fields = new LinkedHashMap<>();

    public String get(String k) {
        return fields.get(k);
    }

    public long getLong(String k) {
        String v = fields.get(k);
        if (v == null) {
            throw mismatch("checkpoint field " + k + " is missing");
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw mismatch("checkpoint field " + k + " is not an integer");
        }
    }

    public Checkpoint put(String k, String v) {
        fields.put(k, v);
        return this;
    }

    public Checkpoint put(String k, long v) {
        fields.put(k, Long.toString(v));
        return this;
    }

    static XmlException mismatch(String m) {
        return new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, m, XmlLocation.UNKNOWN);
    }


    String body() {
        StringBuilder b = new StringBuilder("{\"format\":\"").append(FORMAT).append("\",\"version\":").append(VERSION);
        for (Map.Entry<String, String> e : fields.entrySet()) {
            b.append(",\"").append(e.getKey()).append("\":\"");
            escape(b, e.getValue());
            b.append('"');
        }
        return b.toString();
    }

    static void escape(StringBuilder b, String v) {
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '"' || c == '\\') {
                b.append('\\').append(c);
            } else if (c < 0x20 || c > 0x7E) {
                b.append(String.format("\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    String text() {
        String body = body();
        return body + ",\"checksum\":\"" + sha256(body + "}") + "\"}\n";
    }


    /** Writes atomically into {@code dir} (created if needed); throws OUTPUT_COMMIT_FAILED on I/O failure. */
    public void write(Path dir) {
        String t = text();
        byte[] b = t.getBytes(StandardCharsets.US_ASCII);
        if (b.length > MAX_BYTES) {
            throw new IllegalStateException("checkpoint above " + MAX_BYTES + " bytes");
        }
        Path tmp = null;
        try {
            Files.createDirectories(dir);
            FileAttribute<?>[] attrs = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                    ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                    : new FileAttribute<?>[0];
            tmp = Files.createTempFile(dir, ".checkpoint.", ".tmp", attrs);
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ch.write(java.nio.ByteBuffer.wrap(b));
                ch.force(true);
            }
            point("checkpoint-temp-written");
            Files.move(tmp, dir.resolve(FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
            point("checkpoint-renamed");
            Stage.syncDirectory(dir);
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot write the checkpoint in " + dir + ": " + e.getMessage(),
                    XmlLocation.UNKNOWN, -1, e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // a hidden temporary name; removed by the next run
                }
            }
        }
    }

    /** Reads and verifies the checkpoint in {@code dir}; null if there is none. Corrupt or foreign files: CHECKPOINT_MISMATCH. */
    public static Checkpoint read(Path dir) {
        Path f = dir.resolve(FILE);
        if (!Files.exists(f)) {
            return null;
        }
        byte[] b;
        try {
            if (Files.size(f) > MAX_BYTES) {
                throw mismatch("checkpoint above " + MAX_BYTES + " bytes");
            }
            b = Files.readAllBytes(f);
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "cannot read the checkpoint: " + e.getMessage(), XmlLocation.UNKNOWN,
                    -1, e);
        }
        String t = new String(b, StandardCharsets.US_ASCII).strip();
        int k = t.lastIndexOf(",\"checksum\":\"");
        if (k < 0 || !t.endsWith("\"}") || t.length() - k != 13 + 64 + 2) {
            throw mismatch("checkpoint is torn or not a checkpoint (no checksum)");
        }
        String body = t.substring(0, k);
        String sum = t.substring(k + 13, k + 13 + 64);
        if (!sha256(body + "}").equals(sum)) {
            throw mismatch("checkpoint checksum does not match (corrupt or torn)");
        }
        Checkpoint c = parse(body + "}");
        return c;
    }

    /** Strict parser of the flat object written by {@link #body()}. */
    static Checkpoint parse(String s) {
        Checkpoint c = new Checkpoint();
        int[] i = {0};
        expect(s, i, '{');
        boolean first = true;
        boolean sawFormat = false;
        boolean sawVersion = false;
        while (true) {
            if (peek(s, i) == '}') {
                i[0]++;
                break;
            }
            if (!first) {
                expect(s, i, ',');
            }
            first = false;
            String key = string(s, i);
            expect(s, i, ':');
            if (key.equals("version")) {
                int st = i[0];
                while (i[0] < s.length() && Character.isDigit(s.charAt(i[0]))) {
                    i[0]++;
                }
                if (!s.substring(st, i[0]).equals(Integer.toString(VERSION))) {
                    throw mismatch("unsupported checkpoint version " + s.substring(st, i[0]));
                }
                sawVersion = true;
                continue;
            }
            String v = string(s, i);
            if (key.equals("format")) {
                if (!v.equals(FORMAT)) {
                    throw mismatch("not an Xmlith checkpoint");
                }
                sawFormat = true;
                continue;
            }
            if (c.fields.put(key, v) != null) {
                throw mismatch("duplicate checkpoint field " + key);
            }
        }
        if (i[0] != s.length() || !sawFormat || !sawVersion) {
            throw mismatch("malformed checkpoint");
        }
        return c;
    }

    private static char peek(String s, int[] i) {
        if (i[0] >= s.length()) {
            throw mismatch("truncated checkpoint");
        }
        return s.charAt(i[0]);
    }

    private static void expect(String s, int[] i, char c) {
        if (peek(s, i) != c) {
            throw mismatch("malformed checkpoint at " + i[0]);
        }
        i[0]++;
    }

    private static String string(String s, int[] i) {
        expect(s, i, '"');
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = peek(s, i);
            i[0]++;
            if (c == '"') {
                return b.toString();
            }
            if (c == '\\') {
                char e = peek(s, i);
                i[0]++;
                if (e == 'u') {
                    if (i[0] + 4 > s.length()) {
                        throw mismatch("truncated checkpoint escape");
                    }
                    b.append((char) Integer.parseInt(s.substring(i[0], i[0] + 4), 16));
                    i[0] += 4;
                } else if (e == '"' || e == '\\') {
                    b.append(e);
                } else {
                    throw mismatch("invalid checkpoint escape");
                }
            } else if (c < 0x20) {
                throw mismatch("control character in checkpoint");
            } else {
                b.append(c);
            }
        }
    }
}
