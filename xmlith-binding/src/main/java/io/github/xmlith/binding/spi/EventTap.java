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
package io.github.xmlith.binding.spi;

import io.github.xmlith.XmlEvent;

/**
 * Optional observer of every event a {@link BindingReader} consumes (validate-, -bind fusion). Invoked
 * after the kernel delivered the event and before the reader acts on it; the cursor is positioned on that event. An
 * exception thrown by the tap aborts the codec read. With a tap, skipped subtrees are delivered event by event.
 */
public interface EventTap {
    void event(XmlEvent e);

    /** Called once when the cursor lease ends (completion, failure or close): release tap-owned working memory. */
    default void leaseEnded() {
    }
}
