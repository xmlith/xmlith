# P4-v1 report

## Run `m9-final-p4-r1-validate`

- git_commit: 5efd9a60bbb16a41c576630c037c5910b9090a55
- java: openjdk version "21.0.10" 2026-01-20 OpenJDK Runtime Environment Homebrew (build 21.0.10) OpenJDK 64-Bit Server VM Homebrew (build 21.0.10, mixed mode, sharing) 
- screening_suitability: UNSUITABLE (load1=1.94; )
- host_class: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)

### B04Validate (µs/op, MiB/s, allocation B/op, CPU ns/op)

| dataset | row | µs/op ±99.9% | MiB/s | alloc B/op | CPU ns/op |
|---|---|---:|---:|---:|---:|
| C03-1M | NATIVE | 2028.1 ± 53.3 | 492.7 | 20472 | 2031728 |
| C03-1M | BRIDGE | 6738.2 ± 1052.1 | 148.3 | 10258412 | 7085598 |
| C03-1M | PROVIDER_DIRECT | 6098.5 ± 389.8 | 163.8 | 7129514 | 7171244 |
| C03-1M | JDK_STREAM | 5261.4 ± 2803.1 | 189.9 | 4205391 | 5709116 |
| C03-10M | NATIVE | 20572.1 ± 9824.7 | 486.1 | 20680 | 20529343 |
| C03-10M | BRIDGE | 67092.7 ± 16400.1 | 149.0 | 101712536 | 68576874 |
| C03-10M | PROVIDER_DIRECT | 59847.9 ± 8290.5 | 167.1 | 69671790 | 62409804 |
| C03-10M | JDK_STREAM | 52216.5 ± 5625.3 | 191.5 | 41217342 | 52758367 |
| ORD-1M | NATIVE | 2322.0 ± 878.4 | 430.8 | 19107 | 2323488 |
| ORD-1M | BRIDGE | 5110.4 ± 988.8 | 195.7 | 5879752 | 5515654 |
| ORD-1M | PROVIDER_DIRECT | 6174.4 ± 3783.9 | 162.0 | 5911930 | 7313073 |
| ORD-1M | JDK_STREAM | 5960.7 ± 4649.2 | 167.8 | 5768630 | 6357567 |
| ORD-10M | NATIVE | 23327.8 ± 13862.2 | 428.7 | 19334 | 23270793 |
| ORD-10M | BRIDGE | 53039.0 ± 5338.4 | 188.5 | 58047581 | 54174354 |
| ORD-10M | PROVIDER_DIRECT | 60208.4 ± 4982.2 | 166.1 | 57566386 | 62843118 |
| ORD-10M | JDK_STREAM | 58679.9 ± 25473.2 | 170.4 | 56871616 | 59564918 |
| ATTR-1M | NATIVE | 3226.3 ± 225.0 | 309.9 | 567086 | 3255700 |
| ATTR-1M | BRIDGE | 7886.0 ± 2041.1 | 126.8 | 16575676 | 8209114 |
| ATTR-1M | PROVIDER_DIRECT | 9131.3 ± 889.5 | 109.5 | 15671115 | 9485080 |
| ATTR-1M | JDK_STREAM | 8637.4 ± 2913.7 | 115.7 | 16588108 | 9034254 |
| NEST-1M | NATIVE | 2344.4 ± 74.8 | 430.5 | 14214 | 2359921 |
| NEST-1M | BRIDGE | 4755.1 ± 322.9 | 212.2 | 4058961 | 5200586 |
| NEST-1M | PROVIDER_DIRECT | 5292.0 ± 600.1 | 190.7 | 4154478 | 6276591 |
| NEST-1M | JDK_STREAM | 4938.5 ± 1431.3 | 204.4 | 4071654 | 5329519 |
| C03-10M-INVLAST | NATIVE | 21268.7 ± 6216.5 | 470.1 | 21390 | 21066858 |
| C03-10M-INVLAST | BRIDGE | 72219.6 ± 38747.1 | 138.5 | 101711975 | 73545660 |
| C03-10M-INVLAST | PROVIDER_DIRECT | 60812.8 ± 6299.8 | 164.4 | 69693289 | 63262843 |
| C03-10M-INVLAST | JDK_STREAM | 49962.6 ± 4332.5 | 200.1 | 41237966 | 51217381 |
| ORD-10M-INVLAST | NATIVE | 23135.2 ± 1507.9 | 432.2 | 19948 | 23176258 |
| ORD-10M-INVLAST | BRIDGE | 51684.4 ± 6868.8 | 193.5 | 58054189 | 53222967 |
| ORD-10M-INVLAST | PROVIDER_DIRECT | 60346.4 ± 17638.7 | 165.7 | 57592532 | 63038137 |
| ORD-10M-INVLAST | JDK_STREAM | 56660.5 ± 1895.9 | 176.5 | 56894742 | 57871130 |
| C03-10M-INVSPARSE | NATIVE | 20423.1 ± 1992.9 | 489.6 | 92783 | 20427860 |
| C03-10M-INVSPARSE | BRIDGE | 68493.5 ± 1986.1 | 146.0 | 102763868 | 69654933 |
| C03-10M-INVSPARSE | PROVIDER_DIRECT | 61903.4 ± 7641.2 | 161.5 | 70955996 | 64492961 |
| C03-10M-INVSPARSE | JDK_STREAM | 50975.0 ± 9089.5 | 196.2 | 42302798 | 52211800 |

| dataset | r_L = NATIVE / fastest JDK | lower bound | r_B = BRIDGE / PROVIDER_DIRECT | lower bound |
|---|---:|---:|---:|---:|
| C03-1M | 2.594 | 1.181 | 0.905 | 0.733 |
| C03-10M | 2.538 | 1.533 | 0.892 | 0.618 |
| ORD-1M | 2.567 | 0.410 | 1.208 | 0.392 |
| ORD-10M | 2.515 | 0.893 | 1.135 | 0.946 |
| ATTR-1M | 2.677 | 1.658 | 1.158 | 0.830 |
| NEST-1M | 2.107 | 1.450 | 1.113 | 0.924 |
| C03-10M-INVLAST (invalid, reported) | 2.349 | 1.660 | 0.842 | 0.491 |
| ORD-10M-INVLAST (invalid, reported) | 2.449 | 1.733 | 1.168 | 0.729 |
| C03-10M-INVSPARSE (invalid, reported) | 2.496 | 1.869 | 0.904 | 0.770 |

**Geomean r_L = 2.493** (lower bound 1.081; threshold ≥ 1.00, stretch ≥ 1.50) → MET (stretch met)  
**Geomean r_B = 1.061** (lower bound 0.711; threshold ≥ 0.80) → NEAR THRESHOLD (REVISE/RERUN)  
P4 (validation part) NOT MET — SCREENING

## Run `m9-final-p4-r1-bind`

- git_commit: 5efd9a60bbb16a41c576630c037c5910b9090a55
- java: openjdk version "21.0.10" 2026-01-20 OpenJDK Runtime Environment Homebrew (build 21.0.10) OpenJDK 64-Bit Server VM Homebrew (build 21.0.10, mixed mode, sharing) 
- screening_suitability: UNSUITABLE (load1=2.95; virtual machine running; other processes 134.5% CPU; )
- host_class: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)

### B04ValidateBind (reported, not gated)

| dataset | row | µs/op | MiB/s | alloc B/op | FUSED speedup vs row |
|---|---|---:|---:|---:|---:|
| C03-1M | BIND_ONLY | 1383.1 | 722.4 | 1650835 | 0.513 |
| C03-1M | VALIDATE_THEN_BIND | 3459.7 | 288.8 | 1671211 | 1.283 |
| C03-1M | FUSED | 2695.7 | 370.7 | 1653136 | 1.000 |
| C03-1M | JAXB_VALIDATING | 12014.8 | 83.2 | 11710298 | 4.457 |
| C03-10M | BIND_ONLY | 13543.0 | 738.3 | 16305116 | 0.521 |
| C03-10M | VALIDATE_THEN_BIND | 33647.4 | 297.2 | 16325697 | 1.295 |
| C03-10M | FUSED | 25992.4 | 384.7 | 16307493 | 1.000 |
| C03-10M | JAXB_VALIDATING | 118886.6 | 84.1 | 116105438 | 4.574 |
| ORD-1M | BIND_ONLY | 1654.8 | 604.5 | 1692877 | 0.576 |
| ORD-1M | VALIDATE_THEN_BIND | 3876.1 | 258.1 | 1711887 | 1.350 |
| ORD-1M | FUSED | 2872.2 | 348.3 | 1695182 | 1.000 |
| ORD-1M | JAXB_VALIDATING | 13156.3 | 76.0 | 11257102 | 4.580 |
| ORD-10M | BIND_ONLY | 16233.3 | 616.0 | 16782344 | 0.539 |
| ORD-10M | VALIDATE_THEN_BIND | 38569.6 | 259.3 | 16801570 | 1.282 |
| ORD-10M | FUSED | 30089.9 | 332.3 | 16784733 | 1.000 |
| ORD-10M | JAXB_VALIDATING | 129649.5 | 77.1 | 111707021 | 4.309 |

## Run `m9-final-p4-compile`

- git_commit: 5efd9a60bbb16a41c576630c037c5910b9090a55
- java: openjdk version "21.0.10" 2026-01-20 OpenJDK Runtime Environment Homebrew (build 21.0.10) OpenJDK 64-Bit Server VM Homebrew (build 21.0.10, mixed mode, sharing) 
- screening_suitability: UNSUITABLE (load1=3.29; virtual machine running; other processes 130.3% CPU; )
- host_class: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)

### B04SchemaCompile (ms, single shot, cold JVM; reported)

| schema | op | ms ±99.9% |
|---|---|---:|
| tx | NATIVE_COMPILE | 15.58 ± 0.57 |
| orders | NATIVE_COMPILE | 14.74 ± 1.30 |
| attr | NATIVE_COMPILE | 13.20 ± 1.14 |
| nest | NATIVE_COMPILE | 13.34 ± 0.68 |
| tx | JDK_COMPILE | 15.83 ± 0.91 |
| orders | JDK_COMPILE | 14.95 ± 0.54 |
| attr | JDK_COMPILE | 14.06 ± 0.96 |
| nest | JDK_COMPILE | 13.84 ± 1.00 |
| tx | DOCUMENT_VALIDATOR_COMPILE | 29.02 ± 2.14 |
| orders | DOCUMENT_VALIDATOR_COMPILE | 26.69 ± 0.96 |
| attr | DOCUMENT_VALIDATOR_COMPILE | 26.33 ± 2.46 |
| nest | DOCUMENT_VALIDATOR_COMPILE | 26.62 ± 1.58 |
| tx | NATIVE_FIRST_USE | 18.02 ± 1.17 |
| orders | NATIVE_FIRST_USE | 16.90 ± 0.37 |
| attr | NATIVE_FIRST_USE | 15.26 ± 0.57 |
| nest | NATIVE_FIRST_USE | 16.73 ± 2.08 |
| tx | JDK_FIRST_USE | 18.18 ± 1.13 |
| orders | JDK_FIRST_USE | 19.17 ± 2.51 |
| attr | JDK_FIRST_USE | 17.70 ± 0.85 |
| nest | JDK_FIRST_USE | 19.91 ± 0.99 |

## Verdict


All results are SCREENING on the development host (ADR-032 §5); formal P4 qualification: **NOT_RUN** (no dedicated Linux x86-64 host).
