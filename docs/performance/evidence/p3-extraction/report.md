# P3 selective-extraction report (protocol P3-v1)

Verdict: **P3 NOT MET — not a qualification run**  
Host class: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)  
Screening suitability: UNSUITABLE (load1=2.79; )  
Commit: `5efd9a60bbb16a41c576630c037c5910b9090a55` (dirty files: 0)  
Jar SHA-256: `84b5ba5bfb6603cb213d1c29a1906bf3dcc6f1145fe7a88973bf156fe592e610`  
Fixture manifest SHA-256: `054c4b9645697bceb9a5bc8439526268cee1d0a13afa3ac067353f8deddc7134` (each fixture verified against it at load)

## Formal qualification (M2-Q.2)

Not a qualification. Blockers:

- only 1 run(s); qualification requires at least 3 rotated runs
- run 1: mode is quick (only frozen runs qualify)
- JMH settings differ from the frozen protocol: jmh-JDK.json B03Project.project20of20 {engine=JDK, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-JDK.json B03Project.project20of20 {engine=JDK, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-JDK.json B03Project.project3of20 {engine=JDK, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-JDK.json B03Project.project3of20 {engine=JDK, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-WOODSTOX.json B03Project.project20of20 {engine=WOODSTOX, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-WOODSTOX.json B03Project.project20of20 {engine=WOODSTOX, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-WOODSTOX.json B03Project.project3of20 {engine=WOODSTOX, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-WOODSTOX.json B03Project.project3of20 {engine=WOODSTOX, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-AALTO.json B03Project.project20of20 {engine=AALTO, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-AALTO.json B03Project.project20of20 {engine=AALTO, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-AALTO.json B03Project.project3of20 {engine=AALTO, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-AALTO.json B03Project.project3of20 {engine=AALTO, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-NATIVE.json B03ProjectNative.project20of20 {engine=NATIVE, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-NATIVE.json B03ProjectNative.project20of20 {engine=NATIVE, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-NATIVE.json B03ProjectNative.project3of20 {engine=NATIVE, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-NATIVE.json B03ProjectNative.project3of20 {engine=NATIVE, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-NATIVE.json B03ProjectNative.project3of20NoPushdown {engine=NATIVE, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-NATIVE.json B03ProjectNative.project3of20NoPushdown {engine=NATIVE, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-NATIVE.json B03ProjectNative.project3of20ViaStaxAdapter {engine=NATIVE, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh-NATIVE.json B03ProjectNative.project3of20ViaStaxAdapter {engine=NATIVE, fixture=C03-100M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- host-start.txt@2026-12-05T16:43:03Z: unsuitable UNSUITABLE (load1=2.65; )
- host-end.txt@2026-12-05T16:45:08Z: unsuitable UNSUITABLE (load1=2.88; )
- 3-of-20 uncertainty: run run1 has no valid uncertainty interval
- provenance host_class is not DEDICATED: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)
- host_class is not DEDICATED: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)
- not a Linux host: Darwin 25.5.0 arm64
- not x86-64: arm64
- frequency governor is not 'performance': n/a (macOS manages P/E-core frequency; not configurable)
- host-start.txt@2026-12-05T16:43:03Z: other processes used 39.7 % CPU (dedicated limit 25 %)
- host-during-JDK.txt@2026-12-05T16:43:06Z: other processes used 79.5 % CPU (dedicated limit 25 %)
- host-during-JDK.txt@2026-12-05T16:43:21Z: other processes used 27.2 % CPU (dedicated limit 25 %)
- host-during-WOODSTOX.txt@2026-12-05T16:43:31Z: other processes used 31.5 % CPU (dedicated limit 25 %)
- host-during-WOODSTOX.txt@2026-12-05T16:43:46Z: other processes used 58.8 % CPU (dedicated limit 25 %)
- host-during-AALTO.txt@2026-12-05T16:43:57Z: other processes used 36.6 % CPU (dedicated limit 25 %)
- host-during-AALTO.txt@2026-12-05T16:44:12Z: other processes used 62.9 % CPU (dedicated limit 25 %)
- host-during-NATIVE.txt@2026-12-05T16:44:21Z: other processes used 39.6 % CPU (dedicated limit 25 %)
- host-during-NATIVE.txt@2026-12-05T16:44:36Z: other processes used 34.4 % CPU (dedicated limit 25 %)
- host-during-NATIVE.txt@2026-12-05T16:44:52Z: other processes used 37.9 % CPU (dedicated limit 25 %)
- host-during-NATIVE.txt@2026-12-05T16:45:07Z: other processes used 40.3 % CPU (dedicated limit 25 %)
- host-end.txt@2026-12-05T16:45:08Z: other processes used 43.9 % CPU (dedicated limit 25 %)

Preflight (`preflight-p3.json`): typed results equal across all rows on every fixture; contenders accepting malformed unprojected or trailing input: {AALTO=[3of20 [memo-overlong-utf8], 20of20 [memo-overlong-utf8]]}. They stay in the gate comparison (conservative for the native engine); the strict-equivalence comparison below excludes them (informational).

## Confirmation summary

| run | engine order (requested = executed) | 3-of-20 geomean | bootstrap 95 % | alloc ≤ 0.5 (fastest / lowest) | 20-of-20 | run verdict |
|---|---|---:|---|---|---|---|
| run1 | [JDK, WOODSTOX, AALTO, NATIVE] | 1.414 | n/a | yes | 1.182 / 1.159 | NOT MET |

## Run `run1`

Engine order requested [JDK, WOODSTOX, AALTO, NATIVE], executed [JDK, WOODSTOX, AALTO, NATIVE].

| workload | fixture | engine | µs/op | MiB/s | ±% (99.9 %) | alloc MB/op | CPU ns/B | GC count | per-fork MiB/s |
|---|---|---|---:|---:|---:|---:|---:|---:|---|
| 3-of-20 | C03-10M | JDK | 30801 | 324.6 | 10.6 | 4.98 | 2.957 | 1 | 324.6 |
| 3-of-20 | C03-10M | WOODSTOX | 19370 | 516.2 | 21.0 | 3.60 | 1.862 | 2 | 516.2 |
| 3-of-20 | C03-10M | AALTO | 14133 | 707.5 | 8.0 | 13.04 | 1.365 | 5 | 707.5 |
| 3-of-20 | C03-100M | JDK | 283249 | 353.0 | 3.8 | 38.78 | 2.708 | 1 | 353.0 |
| 3-of-20 | C03-100M | WOODSTOX | 197951 | 505.2 | 41.7 | 35.97 | 1.881 | 1 | 505.2 |
| 3-of-20 | C03-100M | AALTO | 142587 | 701.3 | 13.3 | 130.13 | 1.367 | 4 | 701.3 |
| 3-of-20 | C03-10M | NATIVE | 10127 | 987.5 | 8.3 | 0.33 | 0.968 | 0 | 987.5 |
| 3-of-20 | C03-100M | NATIVE | 99534 | 1004.7 | 0.9 | 2.89 | 0.954 | 0 | 1004.7 |
| 3-of-20 no pushdown | C03-10M | NATIVE | 10157 | 984.5 | 0.3 | 0.64 | 0.972 | 0 | 984.5 |
| 3-of-20 no pushdown | C03-100M | NATIVE | 100335 | 996.7 | 1.5 | 5.97 | 0.962 | 0 | 996.7 |
| 3-of-20 via StAX adapter | C03-10M | NATIVE | 12984 | 770.2 | 1.1 | 3.75 | 1.247 | 1 | 770.2 |
| 3-of-20 via StAX adapter | C03-100M | NATIVE | 128661 | 777.2 | 5.6 | 25.91 | 1.240 | 2 | 777.2 |
| 20-of-20 | C03-10M | JDK | 34469 | 290.1 | 9.2 | 39.18 | 3.332 | 6 | 290.1 |
| 20-of-20 | C03-10M | WOODSTOX | 23400 | 427.3 | 8.8 | 22.90 | 2.261 | 5 | 427.3 |
| 20-of-20 | C03-10M | AALTO | 19347 | 516.8 | 16.0 | 32.34 | 1.858 | 8 | 516.8 |
| 20-of-20 | C03-100M | JDK | 349672 | 286.0 | 3.9 | 390.93 | 3.353 | 5 | 286.0 |
| 20-of-20 | C03-100M | WOODSTOX | 230067 | 434.7 | 6.3 | 228.68 | 2.207 | 5 | 434.7 |
| 20-of-20 | C03-100M | AALTO | 189998 | 526.3 | 10.8 | 322.84 | 1.816 | 8 | 526.3 |
| 20-of-20 | C03-10M | NATIVE | 16372 | 610.8 | 7.4 | 13.06 | 1.585 | 4 | 610.8 |
| 20-of-20 | C03-100M | NATIVE | 163985 | 609.8 | 14.5 | 129.57 | 1.579 | 4 | 609.8 |

### 3-of-20 (gate ≥ 1.50× fastest optimized StAX)

| fixture | fastest contender | NATIVE / fastest | propagated range | strict-equivalence fastest | NATIVE / strict | no-pushdown / fastest | StAX adapter / fastest |
|---|---|---:|---|---|---:|---:|---:|
| C03-10M | AALTO | **1.396** | 1.234–1.557 | WOODSTOX | 1.913 | 1.391 | 1.089 |
| C03-100M | AALTO | **1.433** | 1.242–1.623 | WOODSTOX | 1.989 | 1.421 | 1.108 |

Geometric mean NATIVE / fastest over 2 fixtures: **1.414** (propagated lower 1.238, fork bootstrap 95 % n/a) → **NOT MET**. Strict-equivalence geomean (contenders that reject all malformed cases; informational): 1.950.

### Allocation (gate ≤ 0.50× fastest and ≤ 0.50× lowest-allocating contender)

| fixture | NATIVE MB/op | fastest (MB/op) | NATIVE / fastest | lowest-allocating (MB/op) | NATIVE / lowest |
|---|---:|---|---:|---|---:|
| C03-10M | 0.33 | AALTO (13.04) | 0.026 | WOODSTOX (3.60) | 0.093 |
| C03-100M | 2.89 | AALTO (130.13) | 0.022 | WOODSTOX (35.97) | 0.080 |

Allocation: **MET**.

### 20-of-20 (no material regression: NATIVE / fastest point estimate ≥ 1.00)

| fixture | fastest contender | NATIVE / fastest | propagated range | disposition |
|---|---|---:|---|---|
| C03-10M | AALTO | 1.182 | 0.973–1.390 | no regression |
| C03-100M | AALTO | 1.159 | 0.949–1.368 | no regression |

Run verdict: **NOT MET** (3-of-20 NOT MET; allocation MET; 20-of-20 no regression).

