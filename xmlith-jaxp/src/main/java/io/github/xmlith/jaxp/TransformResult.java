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
package io.github.xmlith.jaxp;

import java.nio.file.Path;
import java.util.List;

/**
 * Outcome of a successful transformation.
 *
 * @param bytesWritten   serialized bytes published to the target
 * @param published      the published file for a file target, else null
 * @param messages       texts of xsl:message instructions kept, bounded by {@link ProviderPolicy#maxMessages()},
 *                       {@link ProviderPolicy#maxMessageChars()} each and {@link ProviderPolicy#maxRetainedMessageChars()}
 *                       in total. Message text is stylesheet-authored and may quote input values: treat it as
 *                       confidential document data (it is not redacted; provider-added locations are opaque ids)
 * @param messageCount   number of xsl:message instructions executed (including those not kept)
 * @param messagesTruncated true if a message was cut to {@code maxMessageChars} or a message was dropped by
 *                       {@code maxMessages} or {@code maxRetainedMessageChars} (added)
 */
public record TransformResult(long bytesWritten, Path published, List<String> messages, long messageCount,
        boolean messagesTruncated) {
    public TransformResult {
        messages = List.copyOf(messages);
    }

    /** The form: {@code messagesTruncated} is derived as {@code messages.size() < messageCount}. */
    public TransformResult(long bytesWritten, Path published, List<String> messages, long messageCount) {
        this(bytesWritten, published, messages, messageCount, messages.size() < messageCount);
    }
}
