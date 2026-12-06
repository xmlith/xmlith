# P2 full-binding report (protocol P2-v1)

Verdict: **P2 NOT MET**

## Summary

| run | binder order | geomean vs JAXB RI (gate ≥ 1.50) | bootstrap 95 % | geomean vs fastest (gate ≥ 1.00) | bootstrap 95 % | alloc ≤ 0.70 | run |
|---|---|---:|---|---:|---|---|---|
| m9-final-p2-r1 | [NATIVE, JAXB_RI, JAXB_STAX_WOODSTOX, JACKSON_XML, HAND_WOODSTOX, HAND_AALTO, HAND_JDK] | 3.614 | n/a | 1.186 | n/a | yes | NOT MET |

## Formal qualification

- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=NATIVE, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=NATIVE, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=NATIVE, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=NATIVE, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JAXB_RI, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JAXB_RI, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JAXB_RI, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JAXB_RI, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JAXB_STAX_WOODSTOX, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JAXB_STAX_WOODSTOX, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JAXB_STAX_WOODSTOX, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JAXB_STAX_WOODSTOX, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JACKSON_XML, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JACKSON_XML, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JACKSON_XML, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=JACKSON_XML, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_WOODSTOX, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_WOODSTOX, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_WOODSTOX, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_WOODSTOX, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_AALTO, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_AALTO, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_AALTO, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_AALTO, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_JDK, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_JDK, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_JDK, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindRead.read {binder=HAND_JDK, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=NATIVE, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=NATIVE, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=NATIVE, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=NATIVE, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JAXB_RI, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JAXB_RI, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JAXB_RI, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JAXB_RI, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JAXB_STAX_WOODSTOX, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JAXB_STAX_WOODSTOX, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JAXB_STAX_WOODSTOX, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JAXB_STAX_WOODSTOX, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JACKSON_XML, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JACKSON_XML, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JACKSON_XML, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=JACKSON_XML, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_WOODSTOX, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_WOODSTOX, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_WOODSTOX, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_WOODSTOX, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_AALTO, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_AALTO, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_AALTO, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_AALTO, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_JDK, fixture=C03-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_JDK, fixture=C03-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_JDK, fixture=ORD-1M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- JMH settings differ from the frozen protocol: jmh.json B05BindWrite.write {binder=HAND_JDK, fixture=ORD-10M}: forks=1 (frozen 3), warmupIterations=2 (frozen 5), warmupTime=1 s (frozen 2 s), measurementIterations=3 (frozen 8), measurementTime=1 s (frozen 2 s), raw data is not 3 forks × 8 iterations
- only 1 run(s); qualification requires at least 3 rotated runs
- run 1: mode is quick (only frozen runs qualify)
- host-start.txt@2026-12-05T16:45:17Z: unsuitable UNSUITABLE (load1=3.29; )
- host-end.txt@2026-12-05T16:50:19Z: unsuitable UNSUITABLE (load1=2.02; )
- P2 vs JAXB RI uncertainty: run m9-final-p2-r1 has no valid uncertainty interval
- P2 vs fastest contender uncertainty: run m9-final-p2-r1 has no valid uncertainty interval
- host_class is not DEDICATED: SCREENING (os=Darwin arch=arm64 virtualization=none; dedicated qualification requires bare-metal Linux x86-64 and XMLENGINE_QUALIFICATION_HOST=1)
- not a Linux host: Darwin 25.5.0 arm64
- not x86-64: arm64
- frequency governor is not 'performance': n/a (macOS manages P/E-core frequency; not configurable)
- host-start.txt@2026-12-05T16:45:17Z: other processes used 46.6 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:45:19Z: other processes used 66.9 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:46:05Z: other processes used 36.8 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:46:20Z: other processes used 36.0 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:46:36Z: other processes used 27.3 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:46:51Z: other processes used 28.4 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:47:06Z: other processes used 26.9 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:47:21Z: other processes used 43.4 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:47:37Z: other processes used 25.3 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:47:52Z: other processes used 26.1 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:48:07Z: other processes used 25.6 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:48:38Z: other processes used 37.7 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:49:39Z: other processes used 31.9 % CPU (dedicated limit 25 %)
- host-during.txt@2026-12-05T16:50:09Z: other processes used 34.0 % CPU (dedicated limit 25 %)
- host-end.txt@2026-12-05T16:50:19Z: other processes used 43.6 % CPU (dedicated limit 25 %)

## Run `m9-final-p2-r1`

| workload | fixture | NATIVE MiB/s | JAXB RI ref | NATIVE / RI | fastest contender | NATIVE / fastest | NATIVE alloc MB/op | RI alloc ref MB/op | alloc ratio |
|---|---|---:|---|---:|---|---:|---:|---:|---:|
| read | C03-1M | 733.0 | JAXB_STAX_WOODSTOX 141.7 | **5.172** | HAND_AALTO 560.1 | **1.309** | 1.65 | 4.86 | 0.340 |
| read | C03-10M | 745.0 | JAXB_STAX_WOODSTOX 144.2 | **5.167** | HAND_AALTO 590.8 | **1.261** | 16.31 | 48.21 | 0.338 |
| read | ORD-1M | 619.5 | JAXB_STAX_WOODSTOX 124.6 | **4.971** | HAND_AALTO 454.7 | **1.362** | 1.69 | 6.12 | 0.277 |
| read | ORD-10M | 627.7 | JAXB_STAX_WOODSTOX 126.5 | **4.961** | HAND_AALTO 488.3 | **1.286** | 16.78 | 60.86 | 0.276 |
| write | C03-1M | 1621.5 | JAXB_RI 553.7 | **2.929** | HAND_AALTO 1410.1 | **1.150** | 0.44 | 1.83 | 0.241 |
| write | C03-10M | 1540.9 | JAXB_STAX_WOODSTOX 516.9 | **2.981** | HAND_AALTO 1375.7 | **1.120** | 4.32 | 18.32 | 0.236 |
| write | ORD-1M | 927.5 | JAXB_STAX_WOODSTOX 413.2 | **2.244** | HAND_AALTO 871.1 | **1.065** | 0.84 | 3.02 | 0.277 |
| write | ORD-10M | 938.2 | JAXB_STAX_WOODSTOX 416.7 | **2.252** | HAND_AALTO 947.0 | **0.991** | 7.84 | 30.13 | 0.260 |

Geomean NATIVE / JAXB RI: **3.614** (propagated lower 3.025, bootstrap n/a) → NEAR THRESHOLD.  
Geomean NATIVE / fastest contender: **1.186** (propagated lower 0.918, bootstrap n/a) → NEAR THRESHOLD.  
Allocation ≤ 0.70 × JAXB RI on every workload: **MET**. Run: **NOT MET**.

