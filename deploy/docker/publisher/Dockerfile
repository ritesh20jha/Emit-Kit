# syntax=docker/dockerfile:1.7
# PUB-03 publisher image: the container that registry publish jobs run in (PUB-04 npm, PUB-05 Python, PUB-06 Maven
# Central). Build from the repo root; this directory is the only build context:
#   docker build -t emitkit/publisher:test deploy/docker/publisher
# Runs with --read-only --user 10001 and no network except the publish proxy. Only the /work and /run/publish tmpfs
# mounts are writable, so HOME, TMPDIR and GRADLE_USER_HOME all point into /work. The JVM ignores TMPDIR, so
# JDK_JAVA_OPTIONS sets java.io.tmpdir. JAVA_TOOL_OPTIONS is not used: the runner sets it on each container.
# Versions: Node 20.20.2 (npm 10.8.2); Python 3.12.16 with build 1.6.1, setuptools 84.2.1, wheel 0.48.0, hatchling
# 1.33.0 and twine 7.0.0; Temurin JDK 21.0.9+10 with Gradle 8.14.7; gnupg, zip and curl from bookworm (not pinned).
# External base images are pinned by tag and index digest, as the toolchain image pins its Go and .NET stages.

# Python tools in a venv. pip is removed before the final stage, so the image has no package manager.
FROM python:3.12.16-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64 AS pytools
RUN python -m venv /opt/venv \
 && /opt/venv/bin/pip install --no-cache-dir build==1.6.1 setuptools==84.2.1 wheel==0.48.0 hatchling==1.33.0 twine==7.0.0 \
 && rm -rf /opt/venv/bin/pip* /opt/venv/lib/python3.12/site-packages/pip*

FROM python:3.12.16-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64
COPY --from=node:20.20.2-bookworm-slim@sha256:2cf067cfed83d5ea958367df9f966191a942351a2df77d6f0193e162b5febfc0 /usr/local/bin/node /usr/local/bin/node
COPY --from=node:20.20.2-bookworm-slim@sha256:2cf067cfed83d5ea958367df9f966191a942351a2df77d6f0193e162b5febfc0 /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/npm
COPY --from=eclipse-temurin:21.0.9_10-jdk-jammy@sha256:41c8a28993a03b5dd042ce1afc7973c9a98bfbbbd6336eb1e32e673b1718d99c /opt/java/openjdk /opt/java/openjdk
COPY --from=gradle:8.14.7-jdk21-jammy@sha256:590c8b9b1f9802e95ab59a2d7645d585706dea40d173064be26a152ac2bd740f /opt/gradle /opt/gradle
COPY --from=pytools /opt/venv /opt/venv

# gpg, zip and curl come from bookworm. apt, dpkg and pip are removed in the same layer, so no package manager remains.
RUN ln -s ../lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
 && ln -s ../lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx \
 && apt-get update \
 && apt-get install -y --no-install-recommends gnupg zip curl \
 && rm -rf /var/lib/apt/lists/* \
 && rm -rf /usr/bin/apt* /usr/bin/dpkg* /usr/local/bin/pip* /usr/local/lib/python3.12/site-packages/pip* \
 && mkdir -p /work /run/publish && chown 10001:10001 /work /run/publish

ENV HOME=/work \
    TMPDIR=/work \
    JDK_JAVA_OPTIONS=-Djava.io.tmpdir=/work \
    GRADLE_USER_HOME=/work/.gradle \
    JAVA_HOME=/opt/java/openjdk \
    GRADLE_HOME=/opt/gradle \
    VIRTUAL_ENV=/opt/venv \
    PATH=/opt/venv/bin:/opt/gradle/bin:/opt/java/openjdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

USER 10001
CMD ["sh"]
