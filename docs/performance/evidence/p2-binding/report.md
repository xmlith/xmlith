# Benchmark report

Report status: COMPLETE  
Host class: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)  
Screening suitability: UNSUITABLE (load1=3.29; )  
Commit: `5efd9a60bbb16a41c576630c037c5910b9090a55` (dirty files: 0)  
Jar SHA-256: `84b5ba5bfb6603cb213d1c29a1906bf3dcc6f1145fe7a88973bf156fe592e610`  
Backend: scalar (only backend in this build)

Preflight: contenders accepting malformed values (comparisons in these modes are against a provider that does less validation; they are kept as references, which is conservative for the native engine):

- AALTO: [rawEvents [text-overlong-utf8], structureOnly [text-overlong-utf8], rawEventsStrings [text-overlong-utf8]]

Source: `bench-results/m9-final-p2-r1/jmh.json`  
Units: MiB/s = input bytes / 2^20 / s; ns/B = ns per input byte; alloc B/B = allocated bytes per input byte; CPU ns/B = process CPU (all JVM threads) per input byte; fork CoV = coefficient of variation of per-fork mean MiB/s; ±% = JMH 99.9% CI half-width relative to score.

## B05BindRead.read

| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-1M | NATIVE | 733.0 | 14.1 | 1.301 | 1.576 | 1.322 | 1.02 | 6 | 4 | n/a% |
| C03-10M | NATIVE | 745.0 | 25.9 | 1.280 | 1.555 | 1.307 | 1.02 | 7 | 7 | n/a% |
| ORD-1M | NATIVE | 619.5 | 10.1 | 1.540 | 1.614 | 1.565 | 1.02 | 5 | 4 | n/a% |
| ORD-10M | NATIVE | 627.7 | 8.7 | 1.519 | 1.600 | 1.559 | 1.03 | 6 | 8 | n/a% |
| C03-1M | JAXB_RI | 126.2 | 6.8 | 7.554 | 4.635 | 7.858 | 1.04 | 3 | 3 | n/a% |
| C03-10M | JAXB_RI | 124.9 | 5.8 | 7.637 | 4.598 | 7.827 | 1.02 | 4 | 7 | n/a% |
| ORD-1M | JAXB_RI | 115.1 | 4.0 | 8.282 | 5.831 | 8.706 | 1.05 | 4 | 5 | n/a% |
| ORD-10M | JAXB_RI | 115.4 | 8.1 | 8.263 | 5.804 | 8.476 | 1.03 | 4 | 9 | n/a% |
| C03-1M | JAXB_STAX_WOODSTOX | 141.7 | 10.5 | 6.729 | 4.700 | 6.832 | 1.02 | 4 | 4 | n/a% |
| C03-10M | JAXB_STAX_WOODSTOX | 144.2 | 4.1 | 6.614 | 4.690 | 6.770 | 1.02 | 4 | 9 | n/a% |
| ORD-1M | JAXB_STAX_WOODSTOX | 124.6 | 3.2 | 7.653 | 6.282 | 7.790 | 1.02 | 4 | 5 | n/a% |
| ORD-10M | JAXB_STAX_WOODSTOX | 126.5 | 8.7 | 7.536 | 6.276 | 7.781 | 1.03 | 5 | 11 | n/a% |
| C03-1M | JACKSON_XML | 336.5 | 7.9 | 2.834 | 2.851 | 2.889 | 1.02 | 5 | 6 | n/a% |
| C03-10M | JACKSON_XML | 339.7 | 2.2 | 2.807 | 2.847 | 2.882 | 1.03 | 5 | 10 | n/a% |
| ORD-1M | JACKSON_XML | 270.3 | 33.5 | 3.528 | 3.998 | 3.586 | 1.02 | 5 | 5 | n/a% |
| ORD-10M | JACKSON_XML | 283.9 | 10.6 | 3.360 | 3.992 | 3.463 | 1.03 | 7 | 10 | n/a% |
| C03-1M | HAND_WOODSTOX | 428.7 | 20.0 | 2.225 | 2.098 | 2.250 | 1.01 | 5 | 4 | n/a% |
| C03-10M | HAND_WOODSTOX | 438.7 | 6.7 | 2.174 | 2.094 | 2.227 | 1.02 | 6 | 9 | n/a% |
| ORD-1M | HAND_WOODSTOX | 372.0 | 18.4 | 2.564 | 3.260 | 2.591 | 1.01 | 5 | 3 | n/a% |
| ORD-10M | HAND_WOODSTOX | 389.2 | 6.5 | 2.451 | 3.256 | 2.506 | 1.02 | 7 | 8 | n/a% |
| C03-1M | HAND_AALTO | 560.1 | 13.5 | 1.703 | 2.999 | 1.724 | 1.01 | 8 | 3 | n/a% |
| C03-10M | HAND_AALTO | 590.8 | 7.0 | 1.614 | 2.994 | 1.656 | 1.03 | 10 | 8 | n/a% |
| ORD-1M | HAND_AALTO | 454.7 | 15.1 | 2.097 | 3.774 | 2.117 | 1.01 | 8 | 4 | n/a% |
| ORD-10M | HAND_AALTO | 488.3 | 12.1 | 1.953 | 3.771 | 1.999 | 1.02 | 10 | 8 | n/a% |
| C03-1M | HAND_JDK | 282.2 | 40.3 | 3.380 | 3.670 | 3.450 | 1.02 | 5 | 3 | n/a% |
| C03-10M | HAND_JDK | 292.1 | 8.7 | 3.265 | 3.853 | 3.343 | 1.02 | 6 | 8 | n/a% |
| ORD-1M | HAND_JDK | 241.7 | 40.2 | 3.945 | 4.352 | 4.023 | 1.02 | 5 | 4 | n/a% |
| ORD-10M | HAND_JDK | 251.0 | 15.7 | 3.799 | 4.567 | 3.883 | 1.02 | 6 | 7 | n/a% |

Throughput ratio (row engine / column engine), and fastest engine per fixture:

| fixture | fastest | NATIVE/JAXB_RI | NATIVE/JAXB_STAX_WOODSTOX | NATIVE/JACKSON_XML | NATIVE/HAND_WOODSTOX | NATIVE/HAND_AALTO | NATIVE/HAND_JDK | JAXB_RI/NATIVE | JAXB_RI/JAXB_STAX_WOODSTOX | JAXB_RI/JACKSON_XML | JAXB_RI/HAND_WOODSTOX | JAXB_RI/HAND_AALTO | JAXB_RI/HAND_JDK | JAXB_STAX_WOODSTOX/NATIVE | JAXB_STAX_WOODSTOX/JAXB_RI | JAXB_STAX_WOODSTOX/JACKSON_XML | JAXB_STAX_WOODSTOX/HAND_WOODSTOX | JAXB_STAX_WOODSTOX/HAND_AALTO | JAXB_STAX_WOODSTOX/HAND_JDK | JACKSON_XML/NATIVE | JACKSON_XML/JAXB_RI | JACKSON_XML/JAXB_STAX_WOODSTOX | JACKSON_XML/HAND_WOODSTOX | JACKSON_XML/HAND_AALTO | JACKSON_XML/HAND_JDK | HAND_WOODSTOX/NATIVE | HAND_WOODSTOX/JAXB_RI | HAND_WOODSTOX/JAXB_STAX_WOODSTOX | HAND_WOODSTOX/JACKSON_XML | HAND_WOODSTOX/HAND_AALTO | HAND_WOODSTOX/HAND_JDK | HAND_AALTO/NATIVE | HAND_AALTO/JAXB_RI | HAND_AALTO/JAXB_STAX_WOODSTOX | HAND_AALTO/JACKSON_XML | HAND_AALTO/HAND_WOODSTOX | HAND_AALTO/HAND_JDK | HAND_JDK/NATIVE | HAND_JDK/JAXB_RI | HAND_JDK/JAXB_STAX_WOODSTOX | HAND_JDK/JACKSON_XML | HAND_JDK/HAND_WOODSTOX | HAND_JDK/HAND_AALTO |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-10M | NATIVE | 5.966 | 5.167 | 2.193 | 1.698 | 1.261 | 2.550 | 0.168 | 0.866 | 0.368 | 0.285 | 0.211 | 0.427 | 0.194 | 1.155 | 0.424 | 0.329 | 0.244 | 0.494 | 0.456 | 2.721 | 2.356 | 0.775 | 0.575 | 1.163 | 0.589 | 3.513 | 3.042 | 1.291 | 0.743 | 1.502 | 0.793 | 4.731 | 4.097 | 1.739 | 1.347 | 2.022 | 0.392 | 2.339 | 2.026 | 0.860 | 0.666 | 0.494 |
| C03-1M | NATIVE | 5.806 | 5.172 | 2.179 | 1.710 | 1.309 | 2.598 | 0.172 | 0.891 | 0.375 | 0.294 | 0.225 | 0.447 | 0.193 | 1.123 | 0.421 | 0.331 | 0.253 | 0.502 | 0.459 | 2.665 | 2.374 | 0.785 | 0.601 | 1.192 | 0.585 | 3.396 | 3.025 | 1.274 | 0.765 | 1.519 | 0.764 | 4.436 | 3.952 | 1.665 | 1.306 | 1.985 | 0.385 | 2.235 | 1.991 | 0.839 | 0.658 | 0.504 |
| ORD-10M | NATIVE | 5.439 | 4.961 | 2.211 | 1.613 | 1.286 | 2.501 | 0.184 | 0.912 | 0.407 | 0.297 | 0.236 | 0.460 | 0.202 | 1.096 | 0.446 | 0.325 | 0.259 | 0.504 | 0.452 | 2.459 | 2.243 | 0.729 | 0.581 | 1.131 | 0.620 | 3.372 | 3.075 | 1.371 | 0.797 | 1.550 | 0.778 | 4.231 | 3.859 | 1.720 | 1.255 | 1.945 | 0.400 | 2.175 | 1.984 | 0.884 | 0.645 | 0.514 |
| ORD-1M | NATIVE | 5.380 | 4.971 | 2.291 | 1.665 | 1.362 | 2.563 | 0.186 | 0.924 | 0.426 | 0.310 | 0.253 | 0.476 | 0.201 | 1.082 | 0.461 | 0.335 | 0.274 | 0.516 | 0.436 | 2.348 | 2.169 | 0.727 | 0.595 | 1.118 | 0.601 | 3.231 | 2.985 | 1.376 | 0.818 | 1.539 | 0.734 | 3.949 | 3.649 | 1.682 | 1.222 | 1.881 | 0.390 | 2.099 | 1.940 | 0.894 | 0.650 | 0.532 |

Geometric mean MiB/s over frozen P1 set [C02-100K, C02-1M, C03-10M, C03-100M, C04-100M, C05-100M, C06-100M]:

| engine | geomean MiB/s | fixtures present |
|---|---:|---:|
| NATIVE | 745.0 | 1/7 |
| JAXB_RI | 124.9 | 1/7 |
| JAXB_STAX_WOODSTOX | 144.2 | 1/7 |
| JACKSON_XML | 339.7 | 1/7 |
| HAND_WOODSTOX | 438.7 | 1/7 |
| HAND_AALTO | 590.8 | 1/7 |
| HAND_JDK | 292.1 | 1/7 |

Geomean of per-fixture ratios (row / column) over the P1 set:

| row \ column | NATIVE | JAXB_RI | JAXB_STAX_WOODSTOX | JACKSON_XML | HAND_WOODSTOX | HAND_AALTO | HAND_JDK |
|---|---:|---:|---:|---:|---:|---:|---:|
| NATIVE | 1.000 | 5.966 | 5.167 | 2.193 | 1.698 | 1.261 | 2.550 |
| JAXB_RI | 0.168 | 1.000 | 0.866 | 0.368 | 0.285 | 0.211 | 0.427 |
| JAXB_STAX_WOODSTOX | 0.194 | 1.155 | 1.000 | 0.424 | 0.329 | 0.244 | 0.494 |
| JACKSON_XML | 0.456 | 2.721 | 2.356 | 1.000 | 0.775 | 0.575 | 1.163 |
| HAND_WOODSTOX | 0.589 | 3.513 | 3.042 | 1.291 | 1.000 | 0.743 | 1.502 |
| HAND_AALTO | 0.793 | 4.731 | 4.097 | 1.739 | 1.347 | 1.000 | 2.022 |
| HAND_JDK | 0.392 | 2.339 | 2.026 | 0.860 | 0.666 | 0.494 | 1.000 |

## B05BindWrite.write

| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-1M | NATIVE | 1621.5 | 2.2 | 0.588 | 0.422 | 0.601 | 1.02 | 4 | 4 | n/a% |
| C03-10M | NATIVE | 1540.9 | 9.8 | 0.619 | 0.412 | 0.632 | 1.02 | 4 | 8 | n/a% |
| ORD-1M | NATIVE | 927.5 | 18.7 | 1.028 | 0.798 | 1.043 | 1.01 | 4 | 4 | n/a% |
| ORD-10M | NATIVE | 938.2 | 11.9 | 1.017 | 0.747 | 1.056 | 1.04 | 4 | 12 | n/a% |
| C03-1M | JAXB_RI | 553.7 | 2.8 | 1.722 | 4.751 | 1.736 | 1.01 | 12 | 3 | n/a% |
| C03-10M | JAXB_RI | 514.2 | 4.6 | 1.855 | 4.742 | 1.868 | 1.01 | 12 | 3 | n/a% |
| ORD-1M | JAXB_RI | 400.2 | 12.9 | 2.383 | 7.195 | 2.398 | 1.01 | 13 | 3 | n/a% |
| ORD-10M | JAXB_RI | 401.4 | 29.6 | 2.376 | 7.174 | 2.390 | 1.01 | 15 | 4 | n/a% |
| C03-1M | JAXB_STAX_WOODSTOX | 536.2 | 6.1 | 1.779 | 1.751 | 1.810 | 1.02 | 5 | 5 | n/a% |
| C03-10M | JAXB_STAX_WOODSTOX | 516.9 | 10.2 | 1.845 | 1.747 | 1.909 | 1.03 | 5 | 10 | n/a% |
| ORD-1M | JAXB_STAX_WOODSTOX | 413.2 | 21.0 | 2.308 | 2.884 | 2.339 | 1.01 | 6 | 4 | n/a% |
| ORD-10M | JAXB_STAX_WOODSTOX | 416.7 | 8.8 | 2.289 | 2.874 | 2.360 | 1.03 | 6 | 10 | n/a% |
| C03-1M | JACKSON_XML | 911.6 | 8.2 | 1.046 | 0.783 | 1.060 | 1.01 | 4 | 5 | n/a% |
| C03-10M | JACKSON_XML | 826.3 | 8.0 | 1.154 | 0.783 | 1.182 | 1.02 | 4 | 7 | n/a% |
| ORD-1M | JACKSON_XML | 749.2 | 7.1 | 1.273 | 1.007 | 1.292 | 1.02 | 4 | 6 | n/a% |
| ORD-10M | JACKSON_XML | 751.2 | 19.6 | 1.270 | 1.005 | 1.326 | 1.04 | 4 | 13 | n/a% |
| C03-1M | HAND_WOODSTOX | 1131.7 | 4.4 | 0.843 | 0.849 | 0.857 | 1.02 | 5 | 4 | n/a% |
| C03-10M | HAND_WOODSTOX | 1128.6 | 27.1 | 0.845 | 0.844 | 0.870 | 1.03 | 5 | 9 | n/a% |
| ORD-1M | HAND_WOODSTOX | 780.2 | 32.5 | 1.222 | 1.708 | 1.234 | 1.01 | 6 | 3 | n/a% |
| ORD-10M | HAND_WOODSTOX | 803.4 | 38.2 | 1.187 | 1.705 | 1.227 | 1.03 | 8 | 10 | n/a% |
| C03-1M | HAND_AALTO | 1410.1 | 14.0 | 0.676 | 0.811 | 0.688 | 1.02 | 6 | 4 | n/a% |
| C03-10M | HAND_AALTO | 1375.7 | 29.0 | 0.693 | 0.818 | 0.714 | 1.03 | 6 | 10 | n/a% |
| ORD-1M | HAND_AALTO | 871.1 | 8.9 | 1.095 | 1.684 | 1.108 | 1.01 | 7 | 3 | n/a% |
| ORD-10M | HAND_AALTO | 947.0 | 31.6 | 1.007 | 1.686 | 1.030 | 1.02 | 9 | 7 | n/a% |
| C03-1M | HAND_JDK | 839.8 | 7.7 | 1.136 | 0.847 | 1.149 | 1.01 | 4 | 4 | n/a% |
| C03-10M | HAND_JDK | 818.2 | 9.6 | 1.166 | 0.843 | 1.203 | 1.03 | 4 | 10 | n/a% |
| ORD-1M | HAND_JDK | 437.2 | 11.7 | 2.181 | 1.730 | 2.214 | 1.01 | 4 | 4 | n/a% |
| ORD-10M | HAND_JDK | 453.3 | 8.8 | 2.104 | 1.729 | 2.179 | 1.04 | 5 | 12 | n/a% |

Throughput ratio (row engine / column engine), and fastest engine per fixture:

| fixture | fastest | NATIVE/JAXB_RI | NATIVE/JAXB_STAX_WOODSTOX | NATIVE/JACKSON_XML | NATIVE/HAND_WOODSTOX | NATIVE/HAND_AALTO | NATIVE/HAND_JDK | JAXB_RI/NATIVE | JAXB_RI/JAXB_STAX_WOODSTOX | JAXB_RI/JACKSON_XML | JAXB_RI/HAND_WOODSTOX | JAXB_RI/HAND_AALTO | JAXB_RI/HAND_JDK | JAXB_STAX_WOODSTOX/NATIVE | JAXB_STAX_WOODSTOX/JAXB_RI | JAXB_STAX_WOODSTOX/JACKSON_XML | JAXB_STAX_WOODSTOX/HAND_WOODSTOX | JAXB_STAX_WOODSTOX/HAND_AALTO | JAXB_STAX_WOODSTOX/HAND_JDK | JACKSON_XML/NATIVE | JACKSON_XML/JAXB_RI | JACKSON_XML/JAXB_STAX_WOODSTOX | JACKSON_XML/HAND_WOODSTOX | JACKSON_XML/HAND_AALTO | JACKSON_XML/HAND_JDK | HAND_WOODSTOX/NATIVE | HAND_WOODSTOX/JAXB_RI | HAND_WOODSTOX/JAXB_STAX_WOODSTOX | HAND_WOODSTOX/JACKSON_XML | HAND_WOODSTOX/HAND_AALTO | HAND_WOODSTOX/HAND_JDK | HAND_AALTO/NATIVE | HAND_AALTO/JAXB_RI | HAND_AALTO/JAXB_STAX_WOODSTOX | HAND_AALTO/JACKSON_XML | HAND_AALTO/HAND_WOODSTOX | HAND_AALTO/HAND_JDK | HAND_JDK/NATIVE | HAND_JDK/JAXB_RI | HAND_JDK/JAXB_STAX_WOODSTOX | HAND_JDK/JACKSON_XML | HAND_JDK/HAND_WOODSTOX | HAND_JDK/HAND_AALTO |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| C03-10M | NATIVE | 2.997 | 2.981 | 1.865 | 1.365 | 1.120 | 1.883 | 0.334 | 0.995 | 0.622 | 0.456 | 0.374 | 0.628 | 0.335 | 1.005 | 0.626 | 0.458 | 0.376 | 0.632 | 0.536 | 1.607 | 1.598 | 0.732 | 0.601 | 1.010 | 0.732 | 2.195 | 2.183 | 1.366 | 0.820 | 1.379 | 0.893 | 2.676 | 2.661 | 1.665 | 1.219 | 1.681 | 0.531 | 1.591 | 1.583 | 0.990 | 0.725 | 0.595 |
| C03-1M | NATIVE | 2.929 | 3.024 | 1.779 | 1.433 | 1.150 | 1.931 | 0.341 | 1.033 | 0.607 | 0.489 | 0.393 | 0.659 | 0.331 | 0.968 | 0.588 | 0.474 | 0.380 | 0.639 | 0.562 | 1.647 | 1.700 | 0.805 | 0.646 | 1.086 | 0.698 | 2.044 | 2.111 | 1.241 | 0.803 | 1.348 | 0.870 | 2.547 | 2.630 | 1.547 | 1.246 | 1.679 | 0.518 | 1.517 | 1.566 | 0.921 | 0.742 | 0.596 |
| ORD-10M | HAND_AALTO | 2.337 | 2.252 | 1.249 | 1.168 | 0.991 | 2.070 | 0.428 | 0.963 | 0.534 | 0.500 | 0.424 | 0.885 | 0.444 | 1.038 | 0.555 | 0.519 | 0.440 | 0.919 | 0.801 | 1.872 | 1.803 | 0.935 | 0.793 | 1.657 | 0.856 | 2.002 | 1.928 | 1.069 | 0.848 | 1.772 | 1.009 | 2.359 | 2.273 | 1.261 | 1.179 | 2.089 | 0.483 | 1.129 | 1.088 | 0.603 | 0.564 | 0.479 |
| ORD-1M | NATIVE | 2.318 | 2.244 | 1.238 | 1.189 | 1.065 | 2.121 | 0.431 | 0.968 | 0.534 | 0.513 | 0.459 | 0.915 | 0.446 | 1.033 | 0.552 | 0.530 | 0.474 | 0.945 | 0.808 | 1.872 | 1.813 | 0.960 | 0.860 | 1.714 | 0.841 | 1.950 | 1.888 | 1.041 | 0.896 | 1.784 | 0.939 | 2.177 | 2.108 | 1.163 | 1.117 | 1.992 | 0.471 | 1.093 | 1.058 | 0.584 | 0.560 | 0.502 |

Geometric mean MiB/s over frozen P1 set [C02-100K, C02-1M, C03-10M, C03-100M, C04-100M, C05-100M, C06-100M]:

| engine | geomean MiB/s | fixtures present |
|---|---:|---:|
| NATIVE | 1540.9 | 1/7 |
| JAXB_RI | 514.2 | 1/7 |
| JAXB_STAX_WOODSTOX | 516.9 | 1/7 |
| JACKSON_XML | 826.3 | 1/7 |
| HAND_WOODSTOX | 1128.6 | 1/7 |
| HAND_AALTO | 1375.7 | 1/7 |
| HAND_JDK | 818.2 | 1/7 |

Geomean of per-fixture ratios (row / column) over the P1 set:

| row \ column | NATIVE | JAXB_RI | JAXB_STAX_WOODSTOX | JACKSON_XML | HAND_WOODSTOX | HAND_AALTO | HAND_JDK |
|---|---:|---:|---:|---:|---:|---:|---:|
| NATIVE | 1.000 | 2.997 | 2.981 | 1.865 | 1.365 | 1.120 | 1.883 |
| JAXB_RI | 0.334 | 1.000 | 0.995 | 0.622 | 0.456 | 0.374 | 0.628 |
| JAXB_STAX_WOODSTOX | 0.335 | 1.005 | 1.000 | 0.626 | 0.458 | 0.376 | 0.632 |
| JACKSON_XML | 0.536 | 1.607 | 1.598 | 1.000 | 0.732 | 0.601 | 1.010 |
| HAND_WOODSTOX | 0.732 | 2.195 | 2.183 | 1.366 | 1.000 | 0.820 | 1.379 |
| HAND_AALTO | 0.893 | 2.676 | 2.661 | 1.665 | 1.219 | 1.000 | 1.681 |
| HAND_JDK | 0.531 | 1.591 | 1.583 | 0.990 | 0.725 | 0.595 | 1.000 |

