# P8 screening — W1 on C08-1G.xml (1073742504 bytes), runs=5

| config | median ms | MiB/s | speedup vs 1 | digest |
|---|---:|---:|---:|---|
| coordinator-only | 1405.3 | 728.7 | — | n/a |
| 1 | 7524.0 | 136.1 | 1.00 | = 1-worker |
| 2 | 4206.0 | 243.5 | 1.79 | = 1-worker |
| 4 | 2301.8 | 444.9 | 3.27 | = 1-worker |
| 8 | 1708.3 | 599.4 | 4.40 | = 1-worker |
| 8-unordered | 1824.3 | 561.3 | 4.12 | order-free |

Host: 15 logical CPUs; JDK 21.0.10. SCREENING unless run on the dedicated host (P789-v1).
