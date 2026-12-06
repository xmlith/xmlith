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
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/**
 * Exclusive ownership of a checkpoint or output directory: an OS file lock on a stable lock file
 * ({@value #NAME}) that is created once and never deleted, so two owners can never hold locks on different inodes. The
 * lock is released by {@link #close()} or by the operating system when the process ends (a killed run never leaves a
 * stale lock). Same-JVM contention ({@link OverlappingFileLockException}) and another process's lock both fail with
 * {@code RUN_IN_PROGRESS}.
 */
public final class RunLock implements AutoCloseable {
    public static final String NAME = ".xmlengine.lock";
    private final FileChannel ch;
    private final FileLock lock;

    private RunLock(FileChannel ch, FileLock lock) {
        this.ch = ch;
        this.lock = lock;
    }

    /** Locks {@code dir} (created if needed) or throws RUN_IN_PROGRESS / OUTPUT_COMMIT_FAILED. */
    public static RunLock acquire(Path dir, String what) {
        FileChannel ch = null;
        try {
            Files.createDirectories(dir);
            ch = FileChannel.open(dir.resolve(NAME), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock l;
            try {
                l = ch.tryLock();
            } catch (OverlappingFileLockException e) {
                l = null;
            }
            if (l == null) {
                throw new XmlException(XmlErrorCode.RUN_IN_PROGRESS, "another run owns the " + what + " " + dir, XmlLocation.UNKNOWN);
            }
            return new RunLock(ch, l);
        } catch (IOException e) {
            close(ch);
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot lock " + dir + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        } catch (RuntimeException e) {
            close(ch);
            throw e;
        }
    }

    @Override
    public void close() {
        try {
            lock.release();
        } catch (IOException ignored) {
            // closing the channel releases it as well
        }
        close(ch);
    }

    private static void close(FileChannel c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
                // nothing else is held
            }
        }
    }
}
