# syntax=docker/dockerfile:1.7
# GEN-12 toolchain image (spec 5.6), extended by GEN-19 with Go 1.23, .NET 8 and Kotlin 2.1, and by GEN-29 with the
# offline test runners. Run from the repo root; deploy/docker/toolchain is the build context:
#   docker build -t emitkit/toolchain:test deploy/docker/toolchain
# Final stage is the pinned python:3.12 base with Node 20, Temurin 21, Go 1.23 and the .NET 8 SDK copied in from pinned
# images, plus Kotlin 2.1, ktlint, vitest, pytest, the JUnit console launcher, kotlin.test and an offline NuGet feed for
# the xUnit tests. Hono and the mock server modules are installed offline next to Node's tools.
# All tools are baked in: the container runs with --network none. Test runners need no network either: vitest and
# pytest are installed here, Go tests are stdlib-only, JUnit and kotlin.test are in /opt/vendor, and .NET restores
# only from /opt/nuget/feed. test.sh section 6 checks that these run under the worker's limits.

# The .NET 8 SDK image, named so that the final stage and the nugetfeed stage share one pinned base.
FROM mcr.microsoft.com/dotnet/sdk:8.0.428-bookworm-slim@sha256:1b955f179b02df4f0eb5fadedaa898cbe44d620a64aab52eec72c8e91d1355b5 AS dotnetsdk

# Global Node tools. Installed under /opt/node so the final stage copies only the modules, not npm.
FROM node:20.20.2-bookworm-slim AS nodetools
RUN npm install -g --prefix /opt/node \
      typescript@5.9.3 prettier@3.10.1 @types/node@20.19.43 \
      commander@11.1.0 @modelcontextprotocol/sdk@1.32.2 \
      hono@4.6.14 @hono/node-server@1.13.7 ajv@8.17.1 ajv-formats@3.0.1 \
      vitest@3.2.4 \
 && npm cache clean --force

# Python tools in a venv, so the final stage can drop pip.
FROM python:3.12.16-slim-bookworm AS pytools
RUN python -m venv /opt/venv \
 && /opt/venv/bin/pip install --no-cache-dir ruff==0.17.5 httpx==0.28.1 pydantic==2.14.4 pytest==8.4.1 \
 && rm -rf /opt/venv/bin/pip* /opt/venv/lib/python3.12/site-packages/pip*

# Offline NuGet feed for the generated xUnit tests. A seed project restores exactly the test project's packages into
# /feed, in the <id>/<version>/ layout a folder feed reads. The restore runs on the same pinned SDK as the final stage.
# Only the files a folder feed reads are kept: .nupkg, .nupkg.sha512 and .nuspec.
FROM dotnetsdk AS nugetfeed
RUN <<EOF
set -e
mkdir /seed && cd /seed
cat > seed.csproj <<'XML'
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
  </PropertyGroup>
  <ItemGroup>
    <PackageReference Include="Microsoft.NET.Test.Sdk" Version="17.14.1" />
    <PackageReference Include="xunit" Version="2.9.3" />
    <PackageReference Include="xunit.runner.visualstudio" Version="2.8.2" />
  </ItemGroup>
</Project>
XML
dotnet restore --packages /feed
find /feed -type f ! \( -name '*.nupkg' -o -name '*.nupkg.sha512' -o -name '*.nuspec' \) -delete
find /feed -mindepth 1 -type d -empty -delete
rm -rf /seed
EOF

# Jackson 2 and the JUnit console jars for javac and the test runner, the google-java-format jar, and the Kotlin SDK's
# ktor and serialization jars plus kotlin.test (all declared in vendor/build.gradle.kts).
FROM gradle:8.14.7-jdk21-jammy AS vendor
WORKDIR /src
COPY vendor/ ./
RUN gradle --no-daemon -q vendorJars toolJars kotlinVendorJars

# Kotlin compiler 2.1.0 and ktlint 1.5.0. The JDK's jar tool unpacks the zip, so no package manager is needed.
FROM eclipse-temurin:21.0.9_10-jdk-jammy AS kotlintool
ARG KOTLIN_VERSION=2.1.0
ARG KTLINT_VERSION=1.5.0
ADD --checksum=sha256:b6698d5728ad8f9edcdd01617d638073191d8a03139cc538a391b4e3759ad297 https://github.com/JetBrains/kotlin/releases/download/v${KOTLIN_VERSION}/kotlin-compiler-${KOTLIN_VERSION}.zip /tmp/kotlinc.zip
ADD --checksum=sha256:a16be01dcc480aab2f55f444b620142152f66e31564b3b9376506d624c28a2ad --chmod=0755 https://github.com/pinterest/ktlint/releases/download/${KTLINT_VERSION}/ktlint /opt/tools/ktlint
RUN cd /opt && jar xf /tmp/kotlinc.zip && mv /opt/kotlinc /opt/kotlin && chmod 0755 /opt/kotlin/bin/* && rm /tmp/kotlinc.zip

FROM python:3.12.16-slim-bookworm
COPY --from=nodetools /usr/local/bin/node /usr/local/bin/node
COPY --from=nodetools /opt/node /opt/node
COPY --from=eclipse-temurin:21.0.9_10-jdk-jammy /opt/java/openjdk /opt/java/openjdk
COPY --from=pytools /opt/venv /opt/venv
COPY --from=vendor /src/build/vendor /opt/vendor
COPY --from=vendor /src/build/tools /opt/tools
COPY --from=vendor /src/build/kotlin-vendor /opt/vendor/kotlin
COPY google-java-format /usr/local/bin/google-java-format
COPY --chmod=0755 check.sh /usr/local/bin/check.sh
# ruff reads its user-level config from $XDG_CONFIG_HOME/ruff/ruff.toml when a project has no config.
COPY ruff.toml /etc/xdg/ruff/ruff.toml
# Go 1.23: stdlib only (the generated Go SDK has no requires). Pin the full 1.23.x tag by digest.
COPY --from=golang:1.23.12-bookworm@sha256:167053a2bb901972bf2c1611f8f52c44d5fe7e762e5cab213708d82c421614db /usr/local/go /opt/go
# .NET 8 SDK. Invariant globalization, so no ICU. The SDK's packs/ hold the net8.0 targeting pack.
COPY --from=dotnetsdk /usr/share/dotnet /opt/dotnet
COPY --from=kotlintool /opt/kotlin /opt/kotlin
COPY --from=kotlintool /opt/tools/ktlint /usr/local/bin/ktlint
COPY nuget.config /opt/nuget/nuget.config
COPY --from=nugetfeed /feed /opt/nuget/feed

# NODE_PATH serves node at runtime. tsc ignores NODE_PATH, so /node_modules (an ancestor of every
# /work path) links to the global modules for module resolution and @types auto-inclusion.
RUN ln -s /opt/node/lib/node_modules /node_modules \
 && ln -s /opt/dotnet/dotnet /usr/local/bin/dotnet \
 && rm -rf /usr/local/bin/pip* /usr/local/lib/python3.12/site-packages/pip* \
          /usr/local/lib/python3.12/site-packages/setuptools* /usr/local/lib/python3.12/site-packages/wheel* \
          /usr/bin/apt* /usr/bin/dpkg* \
 && mkdir -p /work && chown 10001:10001 /work

# .NET keeps the files behind its named mutexes under $XDG_RUNTIME_DIR. The image has no /run/user/10001, so check.sh
# sets XDG_RUNTIME_DIR to a per-run dir under its $TMP in the csharp block, not to a value baked into the image.
ENV JAVA_HOME=/opt/java/openjdk \
    NODE_PATH=/opt/node/lib/node_modules \
    VIRTUAL_ENV=/opt/venv \
    HOME=/work \
    XDG_CONFIG_HOME=/etc/xdg \
    GOROOT=/opt/go \
    GOTOOLCHAIN=local \
    GOPROXY=off \
    GOSUMDB=off \
    GOFLAGS=-mod=readonly \
    CGO_ENABLED=0 \
    DOTNET_ROOT=/opt/dotnet \
    DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1 \
    DOTNET_NOLOGO=1 \
    DOTNET_CLI_TELEMETRY_OPTOUT=1 \
    DOTNET_SKIP_FIRST_TIME_EXPERIENCE=1 \
    DOTNET_CLI_WORKLOAD_UPDATE_NOTIFY_DISABLE=1 \
    DOTNET_GENERATE_ASPNET_CERTIFICATE=false \
    DOTNET_gcServer=0 \
    MSBUILDDISABLENODEREUSE=1 \
    KOTLIN_HOME=/opt/kotlin \
    PATH=/opt/go/bin:/opt/kotlin/bin:/opt/venv/bin:/opt/java/openjdk/bin:/opt/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

# Seed a read-only Go build cache so check.sh's go vet starts warm. A cold vet of a fixture that imports net/http
# compiles the stdlib first (~60 s at 1 CPU). This RUN builds the stdlib and vets a throwaway module that imports the
# common stdlib packages, which also computes their vet facts. It runs after the ENV block above because the cache keys
# depend on GOROOT, GOFLAGS, CGO_ENABLED and GOTOOLCHAIN. check.sh copies /opt/go-cache into each run's GOCACHE.
RUN mkdir -p /tmp/warm && cd /tmp/warm \
 && printf 'module warm\n\ngo 1.23\n' > go.mod \
 && printf 'package warm\n\nimport (\n\t_ "context"\n\t_ "encoding/json"\n\t_ "mime/multipart"\n\t_ "net/http"\n\t_ "net/url"\n\t_ "time"\n)\n' > warm.go \
 && GOCACHE=/opt/go-cache GOPATH=/tmp/gopath go build std \
 && GOCACHE=/opt/go-cache GOPATH=/tmp/gopath go vet ./... \
 && chmod -R a+rX /opt/go-cache \
 && rm -rf /tmp/warm /tmp/gopath

USER 10001
ENTRYPOINT ["/usr/local/bin/check.sh"]
