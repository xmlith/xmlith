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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * Versioned, unambiguous canonical identity encoding. Every value is written as a one-byte type tag
 * followed by an 8-byte big-endian length and the value bytes; maps are a tag, an entry count and the entries in
 * ascending key order; field names are length-prefixed. Two distinct typed inputs therefore never encode to the same
 * bytes, whatever characters the values contain. Strings must be well-formed Unicode (unpaired surrogates are
 * rejected). The encoding is fed into SHA-256; {@link #hex()} is the identity. Never use {@code toString()} or
 * delimiter concatenation for semantic identity.
 */
public final class CanonicalId {
    /** Encoding version; part of every digest so a later version can never collide with this one. */
    public static final int VERSION = 2;
    private static final byte STR = 'S';
    private static final byte LONG = 'L';
    private static final byte BOOL = 'B';
    private static final byte DEC = 'D';
    private static final byte INT = 'I';
    private static final byte NULL = 'N';
    private static final byte MAP = 'M';
    private static final byte FIELD = 'F';
    private static final byte BYTES = 'X';
    private final MessageDigest md;

    private CanonicalId(String domain) {
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        md.update("xmlengine-canonical-id".getBytes(StandardCharsets.US_ASCII));
        len(VERSION);
        raw(STR, utf8(domain));
    }

    /** A new encoder for one identity domain (for example {@code "batch-run"}). */
    public static CanonicalId of(String domain) {
        return new CanonicalId(domain);
    }

    /** Starts a named field; the next value call is its value. */
    public CanonicalId field(String name) {
        raw(FIELD, utf8(name));
        return this;
    }

    public CanonicalId str(String v) {
        if (v == null) {
            return nul();
        }
        raw(STR, utf8(v));
        return this;
    }

    public CanonicalId num(long v) {
        md.update(LONG);
        len(v);
        return this;
    }

    public CanonicalId bool(boolean v) {
        md.update(BOOL);
        md.update((byte) (v ? 1 : 0));
        return this;
    }

    /** Exact decimal: unscaled value bytes and scale (1.0 and 1.00 are distinct identities). */
    public CanonicalId dec(BigDecimal v) {
        md.update(DEC);
        len(v.scale());
        raw(DEC, v.unscaledValue().toByteArray());
        return this;
    }

    public CanonicalId integer(BigInteger v) {
        raw(INT, v.toByteArray());
        return this;
    }

    public CanonicalId bytes(byte[] v) {
        raw(BYTES, v);
        return this;
    }

    public CanonicalId nul() {
        md.update(NULL);
        return this;
    }

    /** A typed value: String, Long/Integer/Short/Byte, Boolean, BigDecimal, BigInteger, byte[], Map or null. */
    public CanonicalId value(Object v) {
        switch (v) {
            case null -> nul();
            case String s -> str(s);
            case Long l -> num(l);
            case Integer i -> num(i);
            case Short s -> num(s);
            case Byte b -> num(b);
            case Boolean b -> bool(b);
            case BigDecimal d -> dec(d);
            case BigInteger i -> integer(i);
            case byte[] b -> bytes(b);
            case Map<?, ?> m -> map(m);
            default -> throw new IllegalArgumentException("no canonical identity encoding for " + v.getClass().getName());
        }
        return this;
    }

    /** A map with String keys, encoded with its size and entries in ascending (UTF-16 code unit) key order. */
    public CanonicalId map(Map<?, ?> m) {
        TreeMap<String, Object> t = new TreeMap<>();
        for (var e : m.entrySet()) {
            if (!(e.getKey() instanceof String k)) {
                throw new IllegalArgumentException("canonical maps need String keys");
            }
            t.put(k, e.getValue());
        }
        md.update(MAP);
        len(t.size());
        for (var e : t.entrySet()) {
            field(e.getKey());
            value(e.getValue());
        }
        return this;
    }

    /** SHA-256 of the encoding as lowercase hex; the encoder must not be used afterwards. */
    public String hex() {
        return HexFormat.of().formatHex(md.digest());
    }

    private void raw(byte tag, byte[] b) {
        md.update(tag);
        len(b.length);
        md.update(b);
    }

    private void len(long n) {
        for (int s = 56; s >= 0; s -= 8) {
            md.update((byte) (n >>> s));
        }
    }

    /** Strict UTF-8: malformed UTF-16 (unpaired surrogates) is rejected, never replaced. */
    static byte[] utf8(String s) {
        try {
            ByteBuffer b = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(s));
            byte[] a = new byte[b.remaining()];
            b.get(a);
            return a;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("identity value is not well-formed Unicode (unpaired surrogate)", e);
        }
    }
}
