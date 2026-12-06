#!/usr/bin/env bash
# Linux functional verification in Docker: fresh export of HEAD, built and tested inside the container file system
# (real Linux kernel semantics for paths, symlinks, permissions) as a non-root user, JDK 21 and/or 25.
#   tools/linux-verify.sh <output-dir> [jdk...]          default jdks: 21 25
# Maven runs offline from a private Docker volume seeded once from ~/.m2 (the host ~/.m2 is mounted read-only and never
# written). W3C suites are copied from testdata/external (fetch them first). Correctness evidence only: container
# timings are never qualification results. The container has no Docker daemon: Docker-dependent integration tests
# (PostgreSQL via Testcontainers, pyarrow readback) are skipped inside it and run on the host against Linux containers.
set -euo pipefail
cd "$(dirname "$0")/.."
out="$1"; shift
jdks=("$@"); [ ${#jdks[@]} -eq 0 ] && jdks=(21 25)
[ -e "$out" ] && { echo "refusing to overwrite $out" >&2; exit 2; }
if [ -n "$(git status --porcelain -- . ':(exclude)bench-results')" ]; then
  echo "working tree is dirty; commit first (the container builds HEAD)" >&2; exit 2
fi
command -v docker >/dev/null || { echo "docker not found" >&2; exit 2; }
[ -d testdata/external/xmlconf ] && [ -d testdata/external/xsts ] || { echo "fetch the W3C suites first" >&2; exit 2; }
head=$(git rev-parse HEAD)
mkdir -p "$out"; out=$(cd "$out" && pwd)
src=$(mktemp -d); trap 'rm -rf "$src"' EXIT
git archive --format=tar.gz -o "$src/src.tar.gz" HEAD
vol=xmlith-linux-verify-m2
# RESEED=1 refreshes the private repository from ~/.m2 (needed after new dependencies, e.g. the adapters)
if [ "${RESEED:-0}" = 1 ] && docker volume inspect "$vol" >/dev/null 2>&1; then docker volume rm "$vol" >/dev/null; fi
if ! docker volume inspect "$vol" >/dev/null 2>&1; then
  docker volume create "$vol" >/dev/null
  docker run --rm -u 0 -v "$HOME/.m2:/seed:ro" -v "$vol:/m2" eclipse-temurin:21-jdk-noble \
    sh -c 'cp -a /seed/repository /seed/wrapper /m2/ && chown -R 10001:10001 /m2'
fi
for v in "${jdks[@]}"; do
  img=xmlith-linux-verify:jdk$v
  docker pull -q "eclipse-temurin:$v-jdk-noble" > /dev/null   # keep the base locally so its digest can be recorded
  docker build -q -t "$img" --build-arg JDK="$v" -f tools/docker/linux-verify.Dockerfile tools/docker > /dev/null
  base=$(docker image inspect "eclipse-temurin:$v-jdk-noble" --format '{{index .RepoDigests 0}}')
  docker run --rm -v "$vol:/home/builder/.m2" -v "$src:/in:ro" -v "$PWD/testdata/external:/ext:ro" -v "$out:/out" "$img" bash -c '
    set -u
    mkdir work && cd work && tar xzf /in/src.tar.gz && cp -R /ext testdata/external
    {
      echo "kernel: $(uname -srm)"
      echo "os: $(. /etc/os-release && echo "$PRETTY_NAME")"
      echo "java: $(java -version 2>&1 | head -1)"
      echo "user: $(id -u):$(id -g) (non-root)"
      echo "fixtures: $(tools/generate-fixtures.sh 2>&1 | tail -1)"
      ./mvnw -B -o -q install -DskipTests > /out/install-jdk'"$v"'.log 2>&1; echo "install (container-local repository, same source): exit $?"
      ./mvnw -B -o -fae verify > /out/verify-jdk'"$v"'.log 2>&1; echo "verify: exit $?"
      tools/host-info.sh 2>/dev/null | grep -E "^(host_class|virtualization|os|arch)" || true
    } > /out/summary-jdk'"$v"'.txt 2>&1'
  {
    echo "Linux functional verification of $head (tools/linux-verify.sh), $(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo "image: $img from $base; docker server $(docker info --format '{{.ServerVersion}} {{.OSType}}/{{.Architecture}} cpus={{.NCPU}}')"
    cat "$out/summary-jdk$v.txt"
    grep -E "Tests run: [0-9]+, Failures: [0-9]+, Errors: [0-9]+, Skipped: [0-9]+$|Reactor Summary|SUCCESS \[|FAILURE \[|BUILD|<<< FAIL" "$out/verify-jdk$v.log" | grep -v "in org\." || true
  } > "$out/linux-jdk$v.txt"
  gzip -9 "$out/verify-jdk$v.log" "$out/install-jdk$v.log"
  rm "$out/summary-jdk$v.txt"
  grep -E "^verify:|BUILD" "$out/linux-jdk$v.txt"
  # fail closed: the container's own exit codes decide this script's status
  grep -q "^install (container-local repository, same source): exit 0$" "$out/linux-jdk$v.txt" \
    && grep -q "^verify: exit 0$" "$out/linux-jdk$v.txt" || { echo "JDK $v: Linux verification FAILED" >&2; failed=1; }
done
exit "${failed:-0}"
