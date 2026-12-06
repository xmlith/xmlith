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

import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * {@code xmlith} entry point ({@code Main-Class}). Uses the raw standard file descriptors (not {@code System.out}, which
 * swallows write errors), so that a failed write to standard output is an I/O failure (exit 3), never a silent
 * success. SIGINT (and SIGTERM) start the JVM shutdown: the hook cancels the run and waits, bounded, until the command
 * has discarded its staged output; the JVM then exits with status 130 (SIGINT) or 143 (SIGTERM).
 */
public final class Main {
    /** How long the shutdown hook waits for cleanup after a cancellation. */
    static final long CANCEL_GRACE_MILLIS = 10_000;

    private Main() {
    }

    public static void main(String[] args) {
        // Optional adapters (Arrow, Parquet) bring SLF4J; without a logging provider SLF4J prints its own internal
        // warnings on standard error, which would break the one-JSON-object-per-line diagnostics contract. Only SLF4J's
        // internal reporting is quietened (overridable with -Dslf4j.internal.verbosity=...); adapter failures still surface.
        if (System.getProperty("slf4j.internal.verbosity") == null) {
            System.setProperty("slf4j.internal.verbosity", "ERROR");
        }
        Cancellation cancel = new Cancellation();
        Thread hook = new Thread(() -> {
            if (!cancel.isFinished()) {
                cancel.cancel();
                cancel.awaitFinished(CANCEL_GRACE_MILLIS);
            }
        }, "xmlith-cancel");
        Runtime.getRuntime().addShutdownHook(hook);
        OutputStream out = new BufferedOutputStream(new FileOutputStream(FileDescriptor.out), 64 * 1024);
        OutputStream err = new FileOutputStream(FileDescriptor.err);
        int exit;
        try {
            exit = new Cli().run(args, new FileInputStream(FileDescriptor.in), out, err, cancel);
        } finally {
            try {
                out.flush(); // provisional output written before a failure is delivered as written (documented)
            } catch (java.io.IOException ignored) {
                // the run's own result already reports output failures
            }
            cancel.markFinished();
        }
        System.exit(exit);
    }
}
