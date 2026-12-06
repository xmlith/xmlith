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

/** One {@code xmlith} command. */
interface Command {
    String name();

    /** One-line summary for the global help. */
    String summary();

    /** Full help text (usage, options, examples); ends with a newline. */
    String help();

    /** Declares the command's options (global options are added by {@link Cli}). */
    void options(Args.Spec spec);

    /** Runs the command; returns the exit code of a completed run, or throws a failure. */
    int run(Args.Parsed args, Context ctx) throws CliException;
}
