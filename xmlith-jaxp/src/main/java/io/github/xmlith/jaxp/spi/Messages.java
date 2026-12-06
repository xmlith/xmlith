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
package io.github.xmlith.jaxp.spi;

import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.jaxp.ProviderPolicy;

/**
 * Bounded retention of provider diagnostic messages (xsl:message): at most {@code maxMessages} texts, each cut to
 * {@code maxMessageChars} on a code-point boundary, at most {@code maxRetainedMessageChars} in total; everything is
 * counted. Bounds the retained copies only: the provider builds each message before the callback receives it. Not
 * thread-safe (one per transformation; providers deliver messages on the transforming thread).
 */
public final class Messages {
    private final int maxMessages;
    private final int maxChars;
    private final long maxTotal;
    private final List<String> kept = new ArrayList<>();
    private long count;
    private long total;
    private boolean truncated;

    public Messages(ProviderPolicy p) {
        this.maxMessages = p.maxMessages();
        this.maxChars = p.maxMessageChars();
        this.maxTotal = p.maxRetainedMessageChars();
    }

    /** Counts one message and keeps a bounded copy of it. */
    public void add(String text) {
        count++;
        String t = text == null ? "" : text;
        if (kept.size() >= maxMessages || total >= maxTotal) {
            truncated = true;
            return;
        }
        int room = (int) Math.min(maxChars, maxTotal - total);
        String k = XmlText.truncate(t, room);
        if (k.length() < t.length()) {
            truncated = true;
        }
        kept.add(k);
        total += k.length();
    }

    public List<String> kept() {
        return kept;
    }

    public long count() {
        return count;
    }

    public boolean truncated() {
        return truncated;
    }
}
