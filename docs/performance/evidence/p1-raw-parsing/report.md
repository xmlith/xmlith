# Benchmark report

Report status: COMPLETE  
Host class: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)  
Screening suitability: UNSUITABLE (load1=3.27; other processes 101.6% CPU; )  
Commit: `5efd9a60bbb16a41c576630c037c5910b9090a55` (dirty files: 0)  
Jar SHA-256: `84b5ba5bfb6603cb213d1c29a1906bf3dcc6f1145fe7a88973bf156fe592e610`  
Backend: scalar (only backend in this build)

Preflight: contenders accepting malformed values (comparisons in these modes are against a provider that does less validation; they are kept as references, which is conservative for the native engine):

- AALTO: [rawEvents [text-overlong-utf8], structureOnly [text-overlong-utf8], rawEventsStrings [text-overlong-utf8]]

Source: `bench-results/m9-final-p1/jmh.json`  
Units: MiB/s = input bytes / 2^20 / s; ns/B = ns per input byte; alloc B/B = allocated bytes per input byte; CPU ns/B = process CPU (all JVM threads) per input byte; fork CoV = coefficient of variation of per-fork mean MiB/s; ±% = JMH 99.9% CI half-width relative to score.

## B01RawEvents.rawEvents

| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C01-1K | JDK | 135.0 | 1.8 | 7.065 | 19.162 | 7.097 | 1.00 | 12 | 2 | n/a% |
| C01-10K | JDK | 262.6 | 2.0 | 3.631 | 2.337 | 3.673 | 1.01 | 4 | 3 | n/a% |
| C02-100K | JDK | 463.2 | 9.4 | 2.059 | 0.685 | 2.079 | 1.01 | 2 | 1 | n/a% |
| C02-1M | JDK | 412.7 | 17.4 | 2.311 | 0.568 | 2.334 | 1.01 | 1 | 0 | n/a% |
| C03-10M | JDK | 352.8 | 3.2 | 2.703 | 0.161 | 2.721 | 1.01 | 1 | 1 | n/a% |
| C03-100M | JDK | 356.9 | 9.5 | 2.672 | 0.159 | 2.673 | 1.00 | 0 | n/a | n/a% |
| C04-100M | JDK | 187.9 | 10.5 | 5.076 | 3.507 | 5.111 | 1.01 | 3 | 2 | n/a% |
| C05-100M | JDK | 272.0 | 5.6 | 3.506 | 0.892 | 3.520 | 1.00 | 2 | 1 | n/a% |
| C06-100M | JDK | 220.1 | 1.4 | 4.332 | 1.598 | 4.355 | 1.00 | 3 | 3 | n/a% |
| C01-1K | WOODSTOX | 456.4 | 4.6 | 2.089 | 4.223 | 2.095 | 1.00 | 8 | 2 | n/a% |
| C01-10K | WOODSTOX | 418.8 | 9.9 | 2.277 | 1.711 | 2.299 | 1.01 | 4 | 3 | n/a% |
| C02-100K | WOODSTOX | 638.6 | 1.6 | 1.493 | 0.738 | 1.502 | 1.01 | 3 | 2 | n/a% |
| C02-1M | WOODSTOX | 535.0 | 8.8 | 1.783 | 0.722 | 1.794 | 1.01 | 2 | 1 | n/a% |
| C03-10M | WOODSTOX | 495.0 | 9.2 | 1.926 | 0.254 | 1.936 | 1.00 | 1 | 1 | n/a% |
| C03-100M | WOODSTOX | 493.7 | 2.8 | 1.932 | 0.253 | 1.936 | 1.00 | 1 | 1 | n/a% |
| C04-100M | WOODSTOX | 278.7 | 14.7 | 3.421 | 4.808 | 3.440 | 1.01 | 6 | 1 | n/a% |
| C05-100M | WOODSTOX | 377.1 | 7.9 | 2.529 | 2.345 | 2.540 | 1.00 | 4 | 2 | n/a% |
| C06-100M | WOODSTOX | 377.0 | 11.4 | 2.530 | 1.668 | 2.545 | 1.01 | 3 | 2 | n/a% |
| C01-1K | AALTO | 626.0 | 12.1 | 1.523 | 4.043 | 1.531 | 1.00 | 12 | 3 | n/a% |
| C01-10K | AALTO | 542.7 | 2.9 | 1.757 | 2.392 | 1.771 | 1.01 | 6 | 3 | n/a% |
| C02-100K | AALTO | 980.9 | 6.2 | 0.972 | 0.966 | 0.981 | 1.01 | 5 | 4 | n/a% |
| C02-1M | AALTO | 840.2 | 15.9 | 1.135 | 0.956 | 1.149 | 1.01 | 4 | 3 | n/a% |
| C03-10M | AALTO | 652.1 | 5.1 | 1.462 | 1.154 | 1.480 | 1.01 | 4 | 5 | n/a% |
| C03-100M | AALTO | 661.3 | 8.8 | 1.442 | 1.151 | 1.448 | 1.00 | 4 | 1 | n/a% |
| C04-100M | AALTO | 402.1 | 11.9 | 2.372 | 4.708 | 2.379 | 1.00 | 10 | 2 | n/a% |
| C05-100M | AALTO | 507.6 | 16.6 | 1.879 | 2.370 | 1.884 | 1.00 | 6 | 1 | n/a% |
| C06-100M | AALTO | 480.7 | 3.0 | 1.984 | 1.692 | 1.992 | 1.00 | 4 | 2 | n/a% |
| C01-1K | NATIVE | 380.4 | 2.3 | 2.507 | 9.666 | 2.522 | 1.01 | 17 | 4 | n/a% |
| C01-10K | NATIVE | 556.7 | 0.8 | 1.713 | 1.219 | 1.728 | 1.01 | 4 | 3 | n/a% |
| C02-100K | NATIVE | 972.5 | 9.1 | 0.981 | 0.122 | 0.983 | 1.00 | 1 | 1 | n/a% |
| C02-1M | NATIVE | 787.7 | 3.5 | 1.211 | 0.012 | 1.215 | 1.00 | 0 | n/a | n/a% |
| C03-10M | NATIVE | 865.8 | 0.7 | 1.101 | 0.002 | 1.104 | 1.00 | 0 | n/a | n/a% |
| C03-100M | NATIVE | 875.3 | 2.1 | 1.089 | 0.000 | 1.095 | 1.00 | 0 | n/a | n/a% |
| C04-100M | NATIVE | 442.5 | 5.5 | 2.155 | 0.000 | 2.155 | 1.00 | 0 | n/a | n/a% |
| C05-100M | NATIVE | 561.9 | 6.6 | 1.697 | 0.000 | 1.698 | 1.00 | 0 | n/a | n/a% |
| C06-100M | NATIVE | 453.1 | 5.0 | 2.105 | 0.000 | 2.108 | 1.00 | 0 | n/a | n/a% |

Throughput ratio (row engine / column engine), and fastest engine per fixture:

| fixture | fastest | JDK/WOODSTOX | JDK/AALTO | JDK/NATIVE | WOODSTOX/JDK | WOODSTOX/AALTO | WOODSTOX/NATIVE | AALTO/JDK | AALTO/WOODSTOX | AALTO/NATIVE | NATIVE/JDK | NATIVE/WOODSTOX | NATIVE/AALTO |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C01-10K | NATIVE | 0.627 | 0.484 | 0.472 | 1.594 | 0.772 | 0.752 | 2.067 | 1.296 | 0.975 | 2.120 | 1.329 | 1.026 |
| C01-1K | AALTO | 0.296 | 0.216 | 0.355 | 3.381 | 0.729 | 1.200 | 4.638 | 1.371 | 1.645 | 2.818 | 0.833 | 0.608 |
| C02-100K | AALTO | 0.725 | 0.472 | 0.476 | 1.379 | 0.651 | 0.657 | 2.118 | 1.536 | 1.009 | 2.100 | 1.523 | 0.991 |
| C02-1M | AALTO | 0.771 | 0.491 | 0.524 | 1.296 | 0.637 | 0.679 | 2.036 | 1.571 | 1.067 | 1.909 | 1.473 | 0.938 |
| C03-100M | NATIVE | 0.723 | 0.540 | 0.408 | 1.383 | 0.747 | 0.564 | 1.853 | 1.339 | 0.755 | 2.453 | 1.773 | 1.324 |
| C03-10M | NATIVE | 0.713 | 0.541 | 0.407 | 1.403 | 0.759 | 0.572 | 1.848 | 1.317 | 0.753 | 2.454 | 1.749 | 1.328 |
| C04-100M | NATIVE | 0.674 | 0.467 | 0.425 | 1.484 | 0.693 | 0.630 | 2.140 | 1.442 | 0.909 | 2.355 | 1.588 | 1.101 |
| C05-100M | NATIVE | 0.721 | 0.536 | 0.484 | 1.386 | 0.743 | 0.671 | 1.866 | 1.346 | 0.903 | 2.066 | 1.490 | 1.107 |
| C06-100M | AALTO | 0.584 | 0.458 | 0.486 | 1.712 | 0.784 | 0.832 | 2.184 | 1.275 | 1.061 | 2.058 | 1.202 | 0.942 |

Geometric mean MiB/s over frozen P1 set [C02-100K, C02-1M, C03-10M, C03-100M, C04-100M, C05-100M, C06-100M]:

| engine | geomean MiB/s | fixtures present |
|---|---:|---:|
| JDK | 309.3 | 7/7 |
| WOODSTOX | 442.2 | 7/7 |
| AALTO | 619.1 | 7/7 |
| NATIVE | 677.3 | 7/7 |

Geomean of per-fixture ratios (row / column) over the P1 set:

| row \ column | JDK | WOODSTOX | AALTO | NATIVE |
|---|---:|---:|---:|---:|
| JDK | 1.000 | 0.699 | 0.500 | 0.457 |
| WOODSTOX | 1.430 | 1.000 | 0.714 | 0.653 |
| AALTO | 2.002 | 1.400 | 1.000 | 0.914 |
| NATIVE | 2.190 | 1.532 | 1.094 | 1.000 |

## B01RawEvents.structureOnly

| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C01-1K | JDK | 134.6 | 1.7 | 7.085 | 18.471 | 7.120 | 1.00 | 11 | 2 | n/a% |
| C01-10K | JDK | 274.7 | 13.4 | 3.472 | 1.547 | 3.516 | 1.01 | 3 | 2 | n/a% |
| C02-100K | JDK | 480.8 | 3.5 | 1.984 | 0.262 | 1.994 | 1.01 | 1 | 1 | n/a% |
| C02-1M | JDK | 464.4 | 1.0 | 2.054 | 0.144 | 2.091 | 1.02 | 0 | n/a | n/a% |
| C03-10M | JDK | 370.7 | 15.1 | 2.572 | 0.004 | 2.580 | 1.00 | 0 | n/a | n/a% |
| C03-100M | JDK | 373.6 | 11.6 | 2.553 | 0.002 | 2.554 | 1.00 | 0 | n/a | n/a% |
| C04-100M | JDK | 249.2 | 6.6 | 3.827 | 0.135 | 3.830 | 1.00 | 0 | n/a | n/a% |
| C05-100M | JDK | 293.6 | 1.5 | 3.248 | 0.025 | 3.250 | 1.00 | 0 | n/a | n/a% |
| C06-100M | JDK | 246.3 | 6.0 | 3.872 | 0.747 | 3.887 | 1.00 | 2 | 1 | n/a% |
| C01-1K | WOODSTOX | 495.9 | 26.4 | 1.923 | 3.181 | 1.934 | 1.01 | 7 | 3 | n/a% |
| C01-10K | WOODSTOX | 477.1 | 1.7 | 1.999 | 0.525 | 2.010 | 1.01 | 1 | 1 | n/a% |
| C02-100K | WOODSTOX | 755.8 | 8.4 | 1.262 | 0.172 | 1.272 | 1.01 | 1 | 1 | n/a% |
| C02-1M | WOODSTOX | 619.0 | 13.6 | 1.541 | 0.151 | 1.546 | 1.00 | 1 | 1 | n/a% |
| C03-10M | WOODSTOX | 547.4 | 0.4 | 1.742 | 0.035 | 1.745 | 1.00 | 0 | n/a | n/a% |
| C03-100M | WOODSTOX | 554.3 | 2.8 | 1.720 | 0.034 | 1.721 | 1.00 | 0 | n/a | n/a% |
| C04-100M | WOODSTOX | 465.9 | 2.3 | 2.047 | 0.402 | 2.062 | 1.01 | 2 | 2 | n/a% |
| C05-100M | WOODSTOX | 426.7 | 8.9 | 2.235 | 1.092 | 2.248 | 1.01 | 3 | 3 | n/a% |
| C06-100M | WOODSTOX | 517.0 | 3.9 | 1.845 | 0.135 | 1.845 | 1.00 | 0 | n/a | n/a% |
| C01-1K | AALTO | 775.7 | 7.5 | 1.229 | 3.001 | 1.234 | 1.00 | 10 | 2 | n/a% |
| C01-10K | AALTO | 779.5 | 5.5 | 1.224 | 1.206 | 1.235 | 1.01 | 5 | 4 | n/a% |
| C02-100K | AALTO | 1348.5 | 28.4 | 0.707 | 0.400 | 0.712 | 1.01 | 3 | 3 | n/a% |
| C02-1M | AALTO | 1179.0 | 1.3 | 0.809 | 0.385 | 0.825 | 1.02 | 3 | 2 | n/a% |
| C03-10M | AALTO | 755.0 | 17.2 | 1.263 | 0.935 | 1.278 | 1.01 | 4 | 5 | n/a% |
| C03-100M | AALTO | 775.8 | 21.9 | 1.229 | 0.932 | 1.234 | 1.00 | 3 | 1 | n/a% |
| C04-100M | AALTO | 708.1 | 4.1 | 1.347 | 0.301 | 1.352 | 1.00 | 2 | 1 | n/a% |
| C05-100M | AALTO | 622.0 | 13.7 | 1.533 | 1.116 | 1.541 | 1.01 | 4 | 3 | n/a% |
| C06-100M | AALTO | 696.0 | 7.6 | 1.370 | 0.159 | 1.373 | 1.00 | 1 | 1 | n/a% |
| C01-1K | NATIVE | 409.1 | 1.5 | 2.331 | 9.666 | 2.346 | 1.01 | 18 | 4 | n/a% |
| C01-10K | NATIVE | 713.2 | 18.1 | 1.337 | 1.218 | 1.350 | 1.01 | 4 | 4 | n/a% |
| C02-100K | NATIVE | 1175.9 | 5.4 | 0.811 | 0.122 | 0.813 | 1.00 | 1 | 1 | n/a% |
| C02-1M | NATIVE | 1005.9 | 12.8 | 0.948 | 0.012 | 0.951 | 1.00 | 0 | n/a | n/a% |
| C03-10M | NATIVE | 1138.7 | 7.0 | 0.837 | 0.002 | 0.839 | 1.00 | 0 | n/a | n/a% |
| C03-100M | NATIVE | 1144.5 | 12.6 | 0.833 | 0.000 | 0.837 | 1.00 | 0 | n/a | n/a% |
| C04-100M | NATIVE | 685.6 | 2.3 | 1.391 | 0.000 | 1.391 | 1.00 | 0 | n/a | n/a% |
| C05-100M | NATIVE | 703.3 | 2.1 | 1.356 | 0.000 | 1.357 | 1.00 | 0 | n/a | n/a% |
| C06-100M | NATIVE | 532.8 | 11.5 | 1.790 | 0.000 | 1.792 | 1.00 | 0 | n/a | n/a% |

Throughput ratio (row engine / column engine), and fastest engine per fixture:

| fixture | fastest | JDK/WOODSTOX | JDK/AALTO | JDK/NATIVE | WOODSTOX/JDK | WOODSTOX/AALTO | WOODSTOX/NATIVE | AALTO/JDK | AALTO/WOODSTOX | AALTO/NATIVE | NATIVE/JDK | NATIVE/WOODSTOX | NATIVE/AALTO |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C01-10K | AALTO | 0.576 | 0.352 | 0.385 | 1.737 | 0.612 | 0.669 | 2.838 | 1.634 | 1.093 | 2.597 | 1.495 | 0.915 |
| C01-1K | AALTO | 0.271 | 0.174 | 0.329 | 3.684 | 0.639 | 1.212 | 5.763 | 1.564 | 1.896 | 3.039 | 0.825 | 0.527 |
| C02-100K | AALTO | 0.636 | 0.357 | 0.409 | 1.572 | 0.560 | 0.643 | 2.805 | 1.784 | 1.147 | 2.446 | 1.556 | 0.872 |
| C02-1M | AALTO | 0.750 | 0.394 | 0.462 | 1.333 | 0.525 | 0.615 | 2.539 | 1.905 | 1.172 | 2.166 | 1.625 | 0.853 |
| C03-100M | NATIVE | 0.674 | 0.482 | 0.326 | 1.484 | 0.715 | 0.484 | 2.077 | 1.399 | 0.678 | 3.063 | 2.065 | 1.475 |
| C03-10M | NATIVE | 0.677 | 0.491 | 0.326 | 1.477 | 0.725 | 0.481 | 2.036 | 1.379 | 0.663 | 3.072 | 2.080 | 1.508 |
| C04-100M | AALTO | 0.535 | 0.352 | 0.363 | 1.870 | 0.658 | 0.680 | 2.842 | 1.520 | 1.033 | 2.752 | 1.472 | 0.968 |
| C05-100M | NATIVE | 0.688 | 0.472 | 0.418 | 1.453 | 0.686 | 0.607 | 2.118 | 1.458 | 0.884 | 2.395 | 1.648 | 1.131 |
| C06-100M | AALTO | 0.476 | 0.354 | 0.462 | 2.099 | 0.743 | 0.970 | 2.826 | 1.346 | 1.306 | 2.163 | 1.031 | 0.765 |

Geometric mean MiB/s over frozen P1 set [C02-100K, C02-1M, C03-10M, C03-100M, C04-100M, C05-100M, C06-100M]:

| engine | geomean MiB/s | fixtures present |
|---|---:|---:|
| JDK | 342.9 | 7/7 |
| WOODSTOX | 546.7 | 7/7 |
| AALTO | 836.0 | 7/7 |
| NATIVE | 876.0 | 7/7 |

Geomean of per-fixture ratios (row / column) over the P1 set:

| row \ column | JDK | WOODSTOX | AALTO | NATIVE |
|---|---:|---:|---:|---:|
| JDK | 1.000 | 0.627 | 0.410 | 0.391 |
| WOODSTOX | 1.594 | 1.000 | 0.654 | 0.624 |
| AALTO | 2.438 | 1.529 | 1.000 | 0.954 |
| NATIVE | 2.555 | 1.602 | 1.048 | 1.000 |

## B01Strings.rawEventsStrings

| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-100M | JDK | 328.1 | 12.5 | 2.907 | 1.412 | 2.920 | 1.00 | 3 | 2 | n/a% |
| C06-100M | JDK | 195.6 | 7.2 | 4.876 | 3.448 | 4.919 | 1.01 | 3 | 2 | n/a% |
| C03-100M | WOODSTOX | 451.3 | 51.5 | 2.113 | 1.543 | 2.105 | 1.00 | 3 | 2 | n/a% |
| C06-100M | WOODSTOX | 383.3 | 11.3 | 2.488 | 3.100 | 2.487 | 1.00 | 5 | 1 | n/a% |
| C03-100M | AALTO | 631.9 | 2.8 | 1.509 | 2.439 | 1.513 | 1.00 | 7 | 2 | n/a% |
| C06-100M | AALTO | 484.1 | 12.2 | 1.970 | 3.124 | 1.975 | 1.00 | 7 | 1 | n/a% |
| C03-100M | NATIVE | 620.2 | 200.9 | 1.538 | 2.562 | 1.437 | 0.94 | 9 | 3 | n/a% |
| C06-100M | NATIVE | 347.1 | 11.9 | 2.748 | 3.537 | 2.741 | 1.00 | 6 | 2 | n/a% |

Throughput ratio (row engine / column engine), and fastest engine per fixture:

| fixture | fastest | JDK/WOODSTOX | JDK/AALTO | JDK/NATIVE | WOODSTOX/JDK | WOODSTOX/AALTO | WOODSTOX/NATIVE | AALTO/JDK | AALTO/WOODSTOX | AALTO/NATIVE | NATIVE/JDK | NATIVE/WOODSTOX | NATIVE/AALTO |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-100M | AALTO | 0.727 | 0.519 | 0.529 | 1.375 | 0.714 | 0.728 | 1.926 | 1.400 | 1.019 | 1.890 | 1.374 | 0.981 |
| C06-100M | AALTO | 0.510 | 0.404 | 0.564 | 1.960 | 0.792 | 1.104 | 2.475 | 1.263 | 1.395 | 1.775 | 0.905 | 0.717 |

Geometric mean MiB/s over frozen P1 set [C02-100K, C02-1M, C03-10M, C03-100M, C04-100M, C05-100M, C06-100M]:

| engine | geomean MiB/s | fixtures present |
|---|---:|---:|
| JDK | 253.3 | 2/7 |
| WOODSTOX | 415.9 | 2/7 |
| AALTO | 553.1 | 2/7 |
| NATIVE | 464.0 | 2/7 |

Geomean of per-fixture ratios (row / column) over the P1 set:

| row \ column | JDK | WOODSTOX | AALTO | NATIVE |
|---|---:|---:|---:|---:|
| JDK | 1.000 | 0.609 | 0.458 | 0.546 |
| WOODSTOX | 1.642 | 1.000 | 0.752 | 0.896 |
| AALTO | 2.183 | 1.330 | 1.000 | 1.192 |
| NATIVE | 1.832 | 1.116 | 0.839 | 1.000 |

## DigestOverhead.light

| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-10M | WOODSTOX | 480.2 | 34.0 | 1.986 | 0.254 | 1.988 | 1.00 | 1 | 1 | n/a% |
| C06-100M | WOODSTOX | 370.2 | 2.7 | 2.576 | 1.668 | 2.597 | 1.01 | 4 | 3 | n/a% |
| C03-10M | AALTO | 652.8 | 12.5 | 1.461 | 1.154 | 1.478 | 1.01 | 4 | 5 | n/a% |
| C06-100M | AALTO | 468.4 | 2.8 | 2.036 | 1.692 | 2.053 | 1.01 | 4 | 3 | n/a% |

Throughput ratio (row engine / column engine), and fastest engine per fixture:

| fixture | fastest | WOODSTOX/AALTO | AALTO/WOODSTOX |
|---|---|---:|---:|
| C03-10M | AALTO | 0.736 | 1.359 |
| C06-100M | AALTO | 0.790 | 1.265 |

Geometric mean MiB/s over frozen P1 set [C02-100K, C02-1M, C03-10M, C03-100M, C04-100M, C05-100M, C06-100M]:

| engine | geomean MiB/s | fixtures present |
|---|---:|---:|
| WOODSTOX | 421.6 | 2/7 |
| AALTO | 552.9 | 2/7 |

Geomean of per-fixture ratios (row / column) over the P1 set:

| row \ column | WOODSTOX | AALTO |
|---|---:|---:|
| WOODSTOX | 1.000 | 0.762 |
| AALTO | 1.312 | 1.000 |

## DigestOverhead.sha256Canonical

| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-10M | WOODSTOX | 100.4 | 7.0 | 9.503 | 15.371 | 9.573 | 1.01 | 8 | 4 | n/a% |
| C06-100M | WOODSTOX | 163.1 | 10.4 | 5.847 | 13.722 | 5.867 | 1.00 | 13 | 3 | n/a% |
| C03-10M | AALTO | 100.8 | 1.7 | 9.465 | 16.272 | 9.525 | 1.01 | 9 | 3 | n/a% |
| C06-100M | AALTO | 182.7 | 18.5 | 5.221 | 13.746 | 5.271 | 1.01 | 13 | 3 | n/a% |

Throughput ratio (row engine / column engine), and fastest engine per fixture:

| fixture | fastest | WOODSTOX/AALTO | AALTO/WOODSTOX |
|---|---|---:|---:|
| C03-10M | AALTO | 0.996 | 1.004 |
| C06-100M | AALTO | 0.893 | 1.120 |

Geometric mean MiB/s over frozen P1 set [C02-100K, C02-1M, C03-10M, C03-100M, C04-100M, C05-100M, C06-100M]:

| engine | geomean MiB/s | fixtures present |
|---|---:|---:|
| WOODSTOX | 127.9 | 2/7 |
| AALTO | 135.7 | 2/7 |

Geomean of per-fixture ratios (row / column) over the P1 set:

| row \ column | WOODSTOX | AALTO |
|---|---:|---:|
| WOODSTOX | 1.000 | 0.943 |
| AALTO | 1.060 | 1.000 |

## P1 RAW_EVENTS evaluation (B01RawEvents.rawEvents)

| fixture | in P1 set | fastest contender | contender MiB/s | NATIVE MiB/s | ratio | approx. propagated range | < 0.80 |
|---|---|---|---:|---:|---:|---|---|
| C01-10K | no (reported) | AALTO | 542.7 | 556.7 | 1.026 | 0.995–1.057 |  |
| C01-1K | no (reported) | AALTO | 626.0 | 380.4 | 0.608 | 0.533–0.682 | **REVIEW** |
| C02-100K | yes | AALTO | 980.9 | 972.5 | 0.991 | 0.882–1.101 |  |
| C02-1M | yes | AALTO | 840.2 | 787.7 | 0.938 | 0.785–1.090 |  |
| C03-100M | yes | AALTO | 661.3 | 875.3 | 1.324 | 1.203–1.444 |  |
| C03-10M | yes | AALTO | 652.1 | 865.8 | 1.328 | 1.260–1.396 |  |
| C04-100M | yes | AALTO | 402.1 | 442.5 | 1.101 | 0.957–1.244 |  |
| C05-100M | yes | AALTO | 507.6 | 561.9 | 1.107 | 0.909–1.305 |  |
| C06-100M | yes | AALTO | 480.7 | 453.1 | 0.942 | 0.887–0.998 |  |

Geometric mean NATIVE / fastest contender over 7/7 P1 fixtures: **1.094**. Screening verdict: NEAR THRESHOLD 0.80 (REVISE/RERUN). Formal qualification requires the dedicated Linux x64 host (NOT_RUN).

Uncertainty (docs/performance/confirmation.md):

- approximate propagated range 0.970–1.215: JMH 99.9 % half-widths combined in quadrature per fixture. This is an *approximation*, not a statistically derived confidence interval; it is never used to round a verdict up.
- fork-level bootstrap 95 % percentile interval n/a (fewer than 2 forks per engine): resamples per-fork mean throughput (10,000 resamples, fixed seed). It reflects between-fork variance within this run only, not between-run or host drift; confirmation of a gate requires rotated repeat runs (`tools/confirm.sh`).

## P1 RAW_EVENTS evaluation (B01RawEvents.structureOnly)

| fixture | in P1 set | fastest contender | contender MiB/s | NATIVE MiB/s | ratio | approx. propagated range | < 0.80 |
|---|---|---|---:|---:|---:|---|---|
| C01-10K | no (reported) | AALTO | 779.5 | 713.2 | 0.915 | 0.742–1.088 |  |
| C01-1K | no (reported) | AALTO | 775.7 | 409.1 | 0.527 | 0.487–0.568 | **REVIEW** |
| C02-100K | yes | AALTO | 1348.5 | 1175.9 | 0.872 | 0.620–1.124 |  |
| C02-1M | yes | AALTO | 1179.0 | 1005.9 | 0.853 | 0.743–0.963 |  |
| C03-100M | yes | AALTO | 775.8 | 1144.5 | 1.475 | 1.102–1.849 |  |
| C03-10M | yes | AALTO | 755.0 | 1138.7 | 1.508 | 1.229–1.788 |  |
| C04-100M | yes | AALTO | 708.1 | 685.6 | 0.968 | 0.922–1.014 |  |
| C05-100M | yes | AALTO | 622.0 | 703.3 | 1.131 | 0.974–1.288 |  |
| C06-100M | yes | AALTO | 696.0 | 532.8 | 0.765 | 0.660–0.871 | **REVIEW** |

Geometric mean NATIVE / fastest contender over 7/7 P1 fixtures: **1.048**. Screening verdict: informational (not a gate). Formal qualification requires the dedicated Linux x64 host (NOT_RUN).

Uncertainty (docs/performance/confirmation.md):

- approximate propagated range 0.868–1.222: JMH 99.9 % half-widths combined in quadrature per fixture. This is an *approximation*, not a statistically derived confidence interval; it is never used to round a verdict up.
- fork-level bootstrap 95 % percentile interval n/a (fewer than 2 forks per engine): resamples per-fork mean throughput (10,000 resamples, fixed seed). It reflects between-fork variance within this run only, not between-run or host drift; confirmation of a gate requires rotated repeat runs (`tools/confirm.sh`).

## P1 RAW_EVENTS evaluation (B01Strings.rawEventsStrings)

| fixture | in P1 set | fastest contender | contender MiB/s | NATIVE MiB/s | ratio | approx. propagated range | < 0.80 |
|---|---|---|---:|---:|---:|---|---|
| C03-100M | yes | AALTO | 631.9 | 620.2 | 0.981 | -0.991–2.954 |  |
| C06-100M | yes | AALTO | 484.1 | 347.1 | 0.717 | 0.595–0.839 | **REVIEW** |

Geometric mean NATIVE / fastest contender over 2/7 P1 fixtures: **0.839**. Screening verdict: informational (not a gate). Formal qualification requires the dedicated Linux x64 host (NOT_RUN).

Uncertainty (docs/performance/confirmation.md):

- approximate propagated range 0.000–1.574: JMH 99.9 % half-widths combined in quadrature per fixture. This is an *approximation*, not a statistically derived confidence interval; it is never used to round a verdict up.
- fork-level bootstrap 95 % percentile interval n/a (fewer than 2 forks per engine): resamples per-fork mean throughput (10,000 resamples, fixed seed). It reflects between-fork variance within this run only, not between-run or host drift; confirmation of a gate requires rotated repeat runs (`tools/confirm.sh`).

