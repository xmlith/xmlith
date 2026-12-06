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
package io.github.xmlith.query;

/**
 * Outcome of one query execution.
 *
 * @param strategy the plan's strategy
 * @param results results delivered
 * @param typeMismatches non-strict diagnostic: values that did not satisfy a comparison because of their type, as
 *        observed by the deciding evaluations (strategy-dependent, Use strict mode for a contract)
 * @param deferredHighWater maximum results held while predicates were unresolved
 * @param managedHighWater managed memory high-water of the run (bytes)
 */
public record QueryReport(Strategy strategy, long results, long typeMismatches, long deferredHighWater, long managedHighWater) {
}
