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
package io.github.xmlith.jdbc;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test connection source: counts connections and statements opened and closed, {@code executeBatch} and
 * {@code commit} calls, and injects commit faults: {@link #loseAckOnCommit} - the n-th commit takes effect and then
 * throws (a lost acknowledgement); {@link #failCommit} - the n-th commit throws without committing.
 */
final class Tracking implements ConnectionSource {
    final ConnectionSource inner;
    final AtomicInteger opened = new AtomicInteger();
    final AtomicInteger closed = new AtomicInteger();
    final AtomicInteger statements = new AtomicInteger();
    final AtomicInteger statementsClosed = new AtomicInteger();
    final AtomicInteger executeBatches = new AtomicInteger();
    final AtomicInteger commits = new AtomicInteger();
    final java.util.concurrent.atomic.AtomicLong commitNanos = new java.util.concurrent.atomic.AtomicLong();
    volatile int loseAckOnCommit = -1;
    volatile int failCommit = -1;
    /** Fault injection: rewrites the update counts of the n-th executeBatch call (1-based); null: none. */
    volatile java.util.function.BiFunction<Integer, int[], int[]> rewriteCounts;

    Tracking(ConnectionSource inner) {
        this.inner = inner;
    }

    Tracking(String applicationName) {
        this(Pg.source(applicationName));
    }

    @Override
    public Connection open() throws SQLException {
        Connection c = inner.open();
        opened.incrementAndGet();
        AtomicBoolean done = new AtomicBoolean();
        return (Connection) Proxy.newProxyInstance(Tracking.class.getClassLoader(), new Class<?>[] {Connection.class}, (p, m, a) -> {
            switch (m.getName()) {
                case "close" -> {
                    if (done.compareAndSet(false, true)) {
                        closed.incrementAndGet();
                    }
                    return call(c, m, a);
                }
                case "commit" -> {
                    int n = commits.incrementAndGet();
                    if (n == failCommit) {
                        c.rollback();
                        throw new SQLException("simulated commit failure (not committed)", "08006");
                    }
                    long t0 = System.nanoTime();
                    Object r = call(c, m, a);
                    commitNanos.addAndGet(System.nanoTime() - t0);
                    if (n == loseAckOnCommit) {
                        throw new SQLException("simulated lost commit acknowledgement (the commit took effect)", "08006");
                    }
                    return r;
                }
                case "prepareStatement", "createStatement", "prepareCall" -> {
                    Statement s = (Statement) call(c, m, a);
                    statements.incrementAndGet();
                    Class<?> type = s instanceof CallableStatement ? CallableStatement.class : s instanceof PreparedStatement
                            ? PreparedStatement.class : Statement.class;
                    return Proxy.newProxyInstance(Tracking.class.getClassLoader(), new Class<?>[] {type}, statement(s));
                }
                default -> {
                    return call(c, m, a);
                }
            }
        });
    }

    private InvocationHandler statement(Statement s) {
        AtomicBoolean done = new AtomicBoolean();
        return (p, m, a) -> {
            if (m.getName().equals("close") && done.compareAndSet(false, true)) {
                statementsClosed.incrementAndGet();
            } else if (m.getName().equals("executeBatch")) {
                int n = executeBatches.incrementAndGet();
                int[] counts = (int[]) call(s, m, a);
                var f = rewriteCounts;
                return f == null ? counts : f.apply(n, counts);
            }
            return call(s, m, a);
        };
    }

    private static Object call(Object target, Method m, Object[] a) throws Throwable {
        try {
            return m.invoke(target, a);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /** Every connection and statement obtained was closed. */
    boolean allClosed() {
        return opened.get() == closed.get() && statements.get() == statementsClosed.get();
    }

    @Override
    public String toString() {
        return "connections " + opened + "/" + closed + " closed, statements " + statements + "/" + statementsClosed + " closed, "
                + "executeBatch " + executeBatches + ", commits " + commits;
    }
}
