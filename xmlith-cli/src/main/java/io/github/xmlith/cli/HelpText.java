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

/** Shared help fragments (each ends with a newline). */
final class HelpText {
    private HelpText() {
    }

    static final String INPUT = """

            Input:
              -i, --input FILE|-         input document (required; - = standard input)
              --gzip auto|yes|no         gzip-compressed input (default auto: detected from the gzip magic bytes)
              --max-compressed-bytes SIZE, --max-gzip-ratio N
                                         gzip bounds (defaults 256M compressed, 200:1 expansion)
            """;

    static final String OUTPUT = """

            Output:
              -o, --output FILE|-        output (default -: standard output)
              --overwrite                replace an existing output file (default: refuse, exit 3; no-clobber)
              --provisional              write output as it is produced (default STAGED: nothing is published
                                         unless the whole run succeeds; files are published atomically)
              --staging-dir DIR          stage standard-output data in a private file in DIR instead of memory
              --max-staged-bytes SIZE    in-memory staging bound for standard output (default 256M)
            """;

    static final String LIMITS = """

            Limits (SIZE accepts K, M, G, T suffixes, binary; defaults: secure profile):
              --limits secure|large-feed base profile (large-feed: 128G input/output, 256M working memory)
              --max-input-bytes SIZE     (256M)      --max-working-memory SIZE (64M)
              --max-depth N              (256)       --max-attributes N        (1024)
              --max-name-length N        (1024)      --max-attribute-value-bytes SIZE (1M)
              --max-text-bytes SIZE      (16M)       --max-distinct-names N    (65536)
              --max-output-bytes SIZE    (256M)      --max-record-bytes SIZE   (16M)
            """;

    static final String RECORDS = """

            Record transform (native; PathExpr v2, not XPath):
              --record PATH              record path (required), e.g. /orders/order
              --field NAME[:TYPE]=PATH   optional field (0..1), in column order; PATH relative to the record
              --required NAME[:TYPE]=PATH
                                         required field (exactly one)
              --derive NAME:TYPE=EXPR    derived value (TYPE decimal|string|boolean)
              --constant NAME=VALUE      constant column
              --filter EXPR              keep records where EXPR is true
              --var NAME[:TYPE]=VALUE    typed variable $NAME (TYPE string|decimal|boolean; default string)
              --ns PREFIX=URI            namespace binding (repeatable)
              --on-error fail|reject     record contract/conversion errors fail the run (default) or reject the record
              TYPE: string (default), int, long, big-integer, decimal, double, boolean, date, date-time,
                    offset-date-time
            """;

    static final String PIPELINE = """
              --schema XSD               fuse native record validation into the run (record profile)
              --validation fail-fast|collect|quarantine
                                         validation policy with --schema (default fail-fast)
              --max-errors N, --schema-root DIR
              --workers N                parallel record execution (default 1; ineligible runs fall back to
                                         sequential, reported with --verbose)
            """;

    static final String CSV = """
              --csv-delimiter C|tab, --csv-no-header, --csv-lf, --csv-neutralize-formulas   (csv)
            """;

    static final String CSV_XML = CSV + """
              --xml-root NAME, --xml-record NAME                                            (xml; default records/record)
            """;
}
