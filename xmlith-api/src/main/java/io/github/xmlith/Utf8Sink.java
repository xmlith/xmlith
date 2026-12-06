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
package io.github.xmlith;

/**
 * Receives borrowed segments of a normalized UTF-8 value.
 *
 * <p>The array is owned by the engine and is valid only for the duration of the call. The
 * sink must not modify it and must not retain a reference to it. A value may be delivered as
 * more than one segment; segment boundaries always fall on code point boundaries.
 */
@FunctionalInterface
public interface Utf8Sink {
    void accept(byte[] bytes, int offset, int length);
}
