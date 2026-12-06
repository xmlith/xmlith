# Linux functional verification image (tools/linux-verify.sh). Correctness only: a container on a developer machine
# is never a performance qualification host (tools/host-info.sh classifies it SCREENING).
ARG JDK=21
FROM eclipse-temurin:${JDK}-jdk-noble
# non-root build user, so permission-based tests are not bypassed by root
RUN useradd -m -u 10001 -s /bin/bash builder
USER builder
WORKDIR /home/builder
