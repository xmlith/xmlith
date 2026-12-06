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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.transform.RunControl;

/**
 * Cooperative cancellation of one CLI run (SIGINT -> {@link #cancel()} from the shutdown hook in {@link Main}).
 * <ul>
 * <li>transform/convert: the library {@link RunControl} (observed per record and at the commit point; nothing is
 * published after a cancellation and staged output is discarded by the pipeline);</li>
 * <li>select/validate/inspect (no RunControl in those APIs): input streams wrapped by {@link #wrap} fail their next
 * read, and query results check {@link #check()}; the CLI then discards its own staged output.</li>
 * </ul>
 * The hook waits (bounded) for {@link #finished()} so cleanup completes before the JVM halts.
 */
final class Cancellation {
    private final RunControl control = new RunControl();
    private final CountDownLatch finished = new CountDownLatch(1);

    void cancel() {
        control.cancel();
    }

    boolean cancelled() {
        return control.cancelled();
    }

    RunControl control() {
        return control;
    }

    /** Throws CANCELLED when cancellation was requested. */
    void check() {
        if (control.cancelled()) {
            throw cancelledException();
        }
    }

    static XmlException cancelledException() {
        return new XmlException(XmlErrorCode.CANCELLED, "cancelled (SIGINT); nothing was published", XmlLocation.UNKNOWN);
    }

    /** Marks the run complete (cleanup done); releases a waiting shutdown hook. */
    void markFinished() {
        finished.countDown();
    }

    boolean isFinished() {
        return finished.getCount() == 0;
    }

    /** Waits up to {@code millis} for {@link #markFinished()}. */
    boolean awaitFinished(long millis) {
        try {
            return finished.await(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** An input stream whose reads fail once cancellation is requested. */
    InputStream wrap(InputStream in) {
        return new FilterInputStream(in) {
            @Override
            public int read() throws IOException {
                gate();
                return super.read();
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                gate();
                return super.read(b, off, len);
            }

            @Override
            public long skip(long n) throws IOException {
                gate();
                return super.skip(n);
            }

            private void gate() throws IOException {
                if (control.cancelled()) {
                    throw new IOException("cancelled");
                }
            }
        };
    }
}
