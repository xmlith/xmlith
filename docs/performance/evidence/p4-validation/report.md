# Benchmark report

Report status: COMPLETE  
Host class: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)  
Screening suitability: UNSUITABLE (load1=1.94; )  
Commit: `5efd9a60bbb16a41c576630c037c5910b9090a55` (dirty files: 0)  
Jar SHA-256: `84b5ba5bfb6603cb213d1c29a1906bf3dcc6f1145fe7a88973bf156fe592e610`  
Backend: scalar (only backend in this build)

Preflight: contenders accepting malformed values (comparisons in these modes are against a provider that does less validation; they are kept as references, which is conservative for the native engine):

- AALTO: [rawEvents [text-overlong-utf8], structureOnly [text-overlong-utf8], rawEventsStrings [text-overlong-utf8]]

Source: `bench-results/m9-final-p4-r1-validate/jmh.json`  
Units: MiB/s = input bytes / 2^20 / s; ns/B = ns per input byte; alloc B/B = allocated bytes per input byte; CPU ns/B = process CPU (all JVM threads) per input byte; fork CoV = coefficient of variation of per-fork mean MiB/s; ±% = JMH 99.9% CI half-width relative to score.

## B04Validate.validate

| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-1M | NATIVE | 492.7 | 2.6 | 1.936 | 0.020 | 1.939 | 1.00 | 0 | n/a | n/a% |
| C03-1M | BRIDGE | 148.3 | 15.6 | 6.431 | 9.791 | 6.763 | 1.05 | 7 | 4 | n/a% |
| C03-1M | PROVIDER_DIRECT | 163.8 | 6.4 | 5.821 | 6.805 | 6.845 | 1.18 | 5 | 4 | n/a% |
| C03-1M | JDK_STREAM | 189.9 | 53.3 | 5.022 | 4.014 | 5.449 | 1.08 | 4 | 4 | n/a% |
| C03-10M | NATIVE | 486.1 | 47.8 | 1.962 | 0.002 | 1.958 | 1.00 | 0 | n/a | n/a% |
| C03-10M | BRIDGE | 149.0 | 24.4 | 6.399 | 9.701 | 6.540 | 1.02 | 8 | 7 | n/a% |
| C03-10M | PROVIDER_DIRECT | 167.1 | 13.9 | 5.708 | 6.645 | 5.952 | 1.04 | 6 | 7 | n/a% |
| C03-10M | JDK_STREAM | 191.5 | 10.8 | 4.980 | 3.931 | 5.032 | 1.01 | 4 | 8 | n/a% |
| ORD-1M | NATIVE | 430.8 | 37.8 | 2.214 | 0.018 | 2.215 | 1.00 | 0 | n/a | n/a% |
| ORD-1M | BRIDGE | 195.7 | 19.3 | 4.872 | 5.606 | 5.259 | 1.08 | 5 | 4 | n/a% |
| ORD-1M | PROVIDER_DIRECT | 162.0 | 61.3 | 5.887 | 5.636 | 6.972 | 1.18 | 5 | 5 | n/a% |
| ORD-1M | JDK_STREAM | 167.8 | 78.0 | 5.683 | 5.500 | 6.061 | 1.07 | 5 | 4 | n/a% |
| ORD-10M | NATIVE | 428.7 | 59.4 | 2.225 | 0.002 | 2.219 | 1.00 | 0 | n/a | n/a% |
| ORD-10M | BRIDGE | 188.5 | 10.1 | 5.058 | 5.536 | 5.166 | 1.02 | 6 | 9 | n/a% |
| ORD-10M | PROVIDER_DIRECT | 166.1 | 8.3 | 5.742 | 5.490 | 5.993 | 1.04 | 6 | 9 | n/a% |
| ORD-10M | JDK_STREAM | 170.4 | 43.4 | 5.596 | 5.424 | 5.681 | 1.01 | 5 | 8 | n/a% |
| ATTR-1M | NATIVE | 309.9 | 7.0 | 3.078 | 0.541 | 3.106 | 1.01 | 1 | 1 | n/a% |
| ATTR-1M | BRIDGE | 126.8 | 25.9 | 7.523 | 15.812 | 7.831 | 1.04 | 9 | 3 | n/a% |
| ATTR-1M | PROVIDER_DIRECT | 109.5 | 9.7 | 8.711 | 14.950 | 9.048 | 1.04 | 7 | 3 | n/a% |
| ATTR-1M | JDK_STREAM | 115.7 | 33.7 | 8.240 | 15.824 | 8.618 | 1.05 | 9 | 3 | n/a% |
| NEST-1M | NATIVE | 430.5 | 3.2 | 2.215 | 0.013 | 2.230 | 1.01 | 0 | n/a | n/a% |
| NEST-1M | BRIDGE | 212.2 | 6.8 | 4.494 | 3.836 | 4.914 | 1.09 | 4 | 4 | n/a% |
| NEST-1M | PROVIDER_DIRECT | 190.7 | 11.3 | 5.001 | 3.926 | 5.931 | 1.19 | 4 | 4 | n/a% |
| NEST-1M | JDK_STREAM | 204.4 | 29.0 | 4.667 | 3.848 | 5.036 | 1.08 | 5 | 5 | n/a% |
| C03-10M-INVLAST | NATIVE | 470.1 | 29.2 | 2.028 | 0.002 | 2.009 | 0.99 | 0 | n/a | n/a% |
| C03-10M-INVLAST | BRIDGE | 138.5 | 53.7 | 6.888 | 9.701 | 7.014 | 1.02 | 8 | 8 | n/a% |
| C03-10M-INVLAST | PROVIDER_DIRECT | 164.4 | 10.4 | 5.800 | 6.647 | 6.034 | 1.04 | 7 | 8 | n/a% |
| C03-10M-INVLAST | JDK_STREAM | 200.1 | 8.7 | 4.765 | 3.933 | 4.885 | 1.02 | 4 | 8 | n/a% |
| ORD-10M-INVLAST | NATIVE | 432.2 | 6.5 | 2.206 | 0.002 | 2.210 | 1.00 | 0 | n/a | n/a% |
| ORD-10M-INVLAST | BRIDGE | 193.5 | 13.3 | 4.929 | 5.536 | 5.076 | 1.03 | 7 | 10 | n/a% |
| ORD-10M-INVLAST | PROVIDER_DIRECT | 165.7 | 29.2 | 5.755 | 5.492 | 6.012 | 1.04 | 5 | 8 | n/a% |
| ORD-10M-INVLAST | JDK_STREAM | 176.5 | 3.3 | 5.404 | 5.426 | 5.519 | 1.02 | 5 | 7 | n/a% |
| C03-10M-INVSPARSE | NATIVE | 489.6 | 9.8 | 1.948 | 0.009 | 1.948 | 1.00 | 0 | n/a | n/a% |
| C03-10M-INVSPARSE | BRIDGE | 146.0 | 2.9 | 6.532 | 9.801 | 6.643 | 1.02 | 8 | 5 | n/a% |
| C03-10M-INVSPARSE | PROVIDER_DIRECT | 161.5 | 12.3 | 5.904 | 6.767 | 6.151 | 1.04 | 7 | 8 | n/a% |
| C03-10M-INVSPARSE | JDK_STREAM | 196.2 | 17.8 | 4.862 | 4.034 | 4.980 | 1.02 | 4 | 7 | n/a% |

Throughput ratio (row engine / column engine), and fastest engine per fixture:

| fixture | fastest | NATIVE/BRIDGE | NATIVE/PROVIDER_DIRECT | NATIVE/JDK_STREAM | BRIDGE/NATIVE | BRIDGE/PROVIDER_DIRECT | BRIDGE/JDK_STREAM | PROVIDER_DIRECT/NATIVE | PROVIDER_DIRECT/BRIDGE | PROVIDER_DIRECT/JDK_STREAM | JDK_STREAM/NATIVE | JDK_STREAM/BRIDGE | JDK_STREAM/PROVIDER_DIRECT |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| ATTR-1M | NATIVE | 2.444 | 2.830 | 2.677 | 0.409 | 1.158 | 1.095 | 0.353 | 0.864 | 0.946 | 0.374 | 0.913 | 1.057 |
| C03-10M | NATIVE | 3.261 | 2.909 | 2.538 | 0.307 | 0.892 | 0.778 | 0.344 | 1.121 | 0.872 | 0.394 | 1.285 | 1.146 |
| C03-10M-INVLAST | NATIVE | 3.396 | 2.859 | 2.349 | 0.295 | 0.842 | 0.692 | 0.350 | 1.188 | 0.822 | 0.426 | 1.445 | 1.217 |
| C03-10M-INVSPARSE | NATIVE | 3.354 | 3.031 | 2.496 | 0.298 | 0.904 | 0.744 | 0.330 | 1.106 | 0.823 | 0.401 | 1.344 | 1.214 |
| C03-1M | NATIVE | 3.322 | 3.007 | 2.594 | 0.301 | 0.905 | 0.781 | 0.333 | 1.105 | 0.863 | 0.385 | 1.281 | 1.159 |
| NEST-1M | NATIVE | 2.028 | 2.257 | 2.107 | 0.493 | 1.113 | 1.039 | 0.443 | 0.899 | 0.933 | 0.475 | 0.963 | 1.072 |
| ORD-10M | NATIVE | 2.274 | 2.581 | 2.515 | 0.440 | 1.135 | 1.106 | 0.387 | 0.881 | 0.975 | 0.398 | 0.904 | 1.026 |
| ORD-10M-INVLAST | NATIVE | 2.234 | 2.608 | 2.449 | 0.448 | 1.168 | 1.096 | 0.383 | 0.856 | 0.939 | 0.408 | 0.912 | 1.065 |
| ORD-1M | NATIVE | 2.201 | 2.659 | 2.567 | 0.454 | 1.208 | 1.166 | 0.376 | 0.828 | 0.965 | 0.390 | 0.857 | 1.036 |

Geometric mean MiB/s over frozen P1 set [C02-100K, C02-1M, C03-10M, C03-100M, C04-100M, C05-100M, C06-100M]:

| engine | geomean MiB/s | fixtures present |
|---|---:|---:|
| NATIVE | 486.1 | 1/7 |
| BRIDGE | 149.0 | 1/7 |
| PROVIDER_DIRECT | 167.1 | 1/7 |
| JDK_STREAM | 191.5 | 1/7 |

Geomean of per-fixture ratios (row / column) over the P1 set:

| row \ column | NATIVE | BRIDGE | PROVIDER_DIRECT | JDK_STREAM |
|---|---:|---:|---:|---:|
| NATIVE | 1.000 | 3.261 | 2.909 | 2.538 |
| BRIDGE | 0.307 | 1.000 | 0.892 | 0.778 |
| PROVIDER_DIRECT | 0.344 | 1.121 | 1.000 | 0.872 |
| JDK_STREAM | 0.394 | 1.285 | 1.146 | 1.000 |

