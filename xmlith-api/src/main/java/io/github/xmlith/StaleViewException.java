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
 * Thrown when a {@link ValueView} is used after the cursor that produced it advanced or closed.
 * Stale views never return reused data.
 */
public final class StaleViewException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public StaleViewException() {
        super("value view expired: the cursor advanced or was closed after the view was obtained");
    }
}
