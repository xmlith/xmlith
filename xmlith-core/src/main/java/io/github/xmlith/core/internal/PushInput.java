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

/**
 * Raw byte queue of a transcoding feeder: holds one accepted chunk (copied); {@code read} returns 0 when it
 * is empty and input has not ended, -1 after the end. Capacity is fixed and reserved by the feeder.
 */
public final class PushInput extends ByteInput {
    private final byte[] q;
    private int head;
    private int tail;
    private boolean ended;

    public PushInput(int capacity) {
        q = new byte[capacity];
    }

    /** Free capacity (after compaction). */
    public int room() {
        if (head == tail) {
            head = tail = 0;
        } else if (head > 0) {
            System.arraycopy(q, head, q, 0, tail - head);
            tail -= head;
            head = 0;
        }
        return q.length - tail;
    }

    /** Copies up to {@code len} bytes; returns the count accepted. */
    public int offer(byte[] b, int off, int len) {
        int n = Math.min(len, room());
        System.arraycopy(b, off, q, tail, n);
        tail += n;
        return n;
    }

    public int queued() {
        return tail - head;
    }

    public void end() {
        ended = true;
    }

    @Override
    public int read(byte[] b, int off, int len) {
        int n = Math.min(len, tail - head);
        if (n == 0) {
            return ended ? -1 : 0;
        }
        System.arraycopy(q, head, b, off, n);
        head += n;
        return n;
    }

    @Override
    void doClose() {
        head = tail = 0;
    }
}
