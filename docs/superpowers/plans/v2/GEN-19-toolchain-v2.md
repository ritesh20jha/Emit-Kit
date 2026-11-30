# GEN-19 · Toolchain image v2: Go, .NET, Kotlin

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The toolchain image runs `check.sh` for Go, C# and Kotlin projects with the same contract as TypeScript, Python and Java, and `test.sh` proves it on one fixture per language.

**Lane:** SBX · **Depends on:** — · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/gen-19`

**Spec:** v2 §6.1 (toolchain image), §11 · **Flag:** none (image only; the languages are reachable only through SDK_GO / SDK_CSHARP / SDK_KOTLIN in CFG-01)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `deploy/docker/toolchain/Dockerfile` (new Go, .NET and Kotlin stages; final stage copies only installed trees)
- Modify: `deploy/docker/toolchain/check.sh` (accepts `go`, `csharp`, `kotlin`)
- Modify: `deploy/docker/toolchain/test.sh` (fixtures and expected counts for the new languages)
- Modify: `deploy/docker/toolchain/VERSION` (`1` → `2`)
- Modify: `deploy/docker/toolchain/vendor/` (Gradle build that fetches the Ktor and kotlinx.serialization jars and the NuGet feed)
- Test: `deploy/docker/toolchain/test.sh` (run against a built image)

## Interfaces

- **Consumes:** the `check.sh` contract from SBX-02: `in.tar` with `src/**` and `languages.txt`; `out.tar` and `report.json` out. `ToolchainContainer` (compile-tests) runs the image with `--network none --read-only --user 10001`.
- **Produces:**
  - `languages.txt` accepts `go`, `csharp`, `kotlin` in addition to `typescript`, `python`, `java`.
  - Per language, `check.sh` records these tool names in `report.json` (`tool` field, one entry per project directory):
    - `go`: `gofmt` (runs `gofmt -w .`), then `go vet` (runs `go vet ./...`). Project marker: `go.mod`.
    - `csharp`: `dotnet format` (runs `dotnet format --no-restore`), then `dotnet build` (runs `dotnet build --no-restore`). Project marker: `*.csproj`.
    - `kotlin`: `ktlint` (runs `ktlint --format "**/*.kt"`), then `kotlinc` (compiles every `.kt` file in the directory into `$WORK_DIR/classes/kotlin`, classpath `$VENDOR_DIR/kotlin/*`). Project marker: `build.gradle.kts`.
  - A language with no project marker records one failed entry (`exitCode` 1), as the existing languages do.
  - Image environment: `GOPROXY=off`, `GOFLAGS=-mod=readonly`, `GOCACHE` and `GOPATH` under `$TMPDIR`, `DOTNET_CLI_HOME` under `$TMPDIR`, `DOTNET_NOLOGO=1`, `DOTNET_CLI_TELEMETRY_OPTOUT=1`, `DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1`, `NUGET_PACKAGES=/opt/nuget/packages` (read-only, pre-filled at build time), `DOTNET_ROOT=/opt/dotnet`.
  - Version 2 of the image. `VERSION` holds `2`.

## Tasks

### Task 1: Failing fixture test for the three languages

- [ ] **Step 1: Write the failing test**

Extend `deploy/docker/toolchain/test.sh`. Keep the three existing sections. Add a fixture for each new language under the staged `src/`:

```sh
mkdir -p "$WORK/stage/src/go" "$WORK/stage/src/cs" "$WORK/stage/src/kt"
printf 'module demo\n\ngo 1.23\n' > "$WORK/stage/src/go/go.mod"
printf 'package main\n\nimport "fmt"\n\nfunc main() { fmt.Println("x") }\n' > "$WORK/stage/src/go/main.go"
cat > "$WORK/stage/src/cs/demo.csproj" <<'EOF'
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
    <Nullable>enable</Nullable>
  </PropertyGroup>
</Project>
EOF
printf 'namespace Demo;\n\npublic static class Program { public static void Main() { } }\n' > "$WORK/stage/src/cs/Program.cs"
printf 'plugins { kotlin("jvm") version "2.1.0" }\n' > "$WORK/stage/src/kt/build.gradle.kts"
printf 'package demo\n\nfun main() { println("x") }\n' > "$WORK/stage/src/kt/Main.kt"
printf 'typescript\npython\njava\ngo\ncsharp\nkotlin\n' > "$WORK/stage/languages.txt"
```

Replace the old `languages.txt` line and the `jq` count with:

```sh
jq -e '(.results | length == 12) and all(.results[]; .exitCode == 0)' "$WORK/report.json" >/dev/null
```

Twelve entries: two per language, one project directory each.

- [ ] **Step 2: Run it — expect FAIL**

Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && sh deploy/docker/toolchain/test.sh`
Expected: `check.sh: unknown language: go` (exit 64) before any new tool runs.

- [ ] **Step 3: Implement**

Nothing in this task. The fixtures are the failing spec. Commit the test file only:

- [ ] **Step 5: Commit**: `git commit -m "test(toolchain): fixtures for go, csharp and kotlin checks"`

### Task 2: Install Go, .NET and Kotlin in the image

- [ ] **Step 1: Write the failing test**

The Task 1 test is still red. Add to `test.sh`, before the fixture run, a tool-presence check:

```sh
echo "== go, dotnet, kotlin tools"
run 'go version && dotnet --list-sdks && kotlinc -version && ktlint --version && test -z "$(command -v npm)"' >/dev/null
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `sh deploy/docker/toolchain/test.sh`
Expected: the `go, dotnet, kotlin tools` step fails with `go: not found`.

- [ ] **Step 3: Implement**

In `Dockerfile`, add three build stages before `FROM python:3.12.16-slim-bookworm`. Pin every image tag and download by version plus SHA-256. Do not use `latest`.

```dockerfile
# Go 1.23 (stdlib only: the generated Go SDK has no third-party modules). Pin the 1.23.x tag by digest.
FROM golang:1.23-bookworm AS gotool

# .NET 8 SDK. Runs in invariant globalization mode (set in the final stage), so no ICU package is needed.
FROM mcr.microsoft.com/dotnet/sdk:8.0-bookworm-slim AS dotnettool
RUN mkdir -p /opt/nuget/packages

# Kotlin compiler and ktlint, fetched and checked at build time. Versions and digests are pinned.
FROM eclipse-temurin:21.0.9_10-jdk-jammy AS kotlintool
ARG KOTLIN_VERSION=2.1.0
ARG KOTLIN_SHA256
ARG KTLINT_VERSION
ARG KTLINT_SHA256
ADD --checksum=sha256:${KOTLIN_SHA256} https://github.com/JetBrains/kotlin/releases/download/v${KOTLIN_VERSION}/kotlin-compiler-${KOTLIN_VERSION}.zip /tmp/kotlinc.zip
ADD --checksum=sha256:${KTLINT_SHA256} https://github.com/pinterest/ktlint/releases/download/${KTLINT_VERSION}/ktlint /opt/tools/ktlint
RUN unzip -q /tmp/kotlinc.zip -d /opt && mv /opt/kotlinc /opt/kotlin && chmod 0755 /opt/tools/ktlint
```

The shape above is the contract. Pin each `ARG` checksum from the upstream release page when you write the change. Do not guess a digest. Concrete rules for the stages:

- `gotool` has no `RUN`. The final stage copies `/usr/local/go` to `/opt/go` (`COPY --from=gotool /usr/local/go /opt/go`). The generated Go SDK is stdlib-only, so no module cache is needed.
- `dotnettool` copies the SDK tree to `/opt/dotnet` (`COPY --from=dotnettool /usr/share/dotnet /opt/dotnet`). The generated C# SDK uses only `System.Net.Http` and `System.Text.Json` from the BCL, so no NuGet packages are fetched. Create an empty `/opt/nuget/packages` in that stage so `NUGET_PACKAGES` resolves.
- The Ktor and kotlinx.serialization jars for the Kotlin SDK come from `vendor/` (new Gradle task `vendorKotlinJars`, output `build/kotlin-vendor`, copied to `/opt/vendor/kotlin/`).
- Symlink `/usr/local/bin/dotnet` to `/opt/dotnet/dotnet` in the existing `RUN ln` line.

Final stage additions:

```dockerfile
COPY --from=gotool /usr/local/go /opt/go
COPY --from=dotnettool /usr/share/dotnet /opt/dotnet
COPY --from=kotlintool /opt/kotlin /opt/kotlin
COPY --from=kotlintool /opt/tools/ktlint /usr/local/bin/ktlint
COPY --from=vendor /src/build/kotlin-vendor /opt/vendor/kotlin
COPY --from=dotnettool /opt/nuget /opt/nuget
ENV GOROOT=/opt/go \
    DOTNET_ROOT=/opt/dotnet \
    DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1 \
    DOTNET_NOLOGO=1 \
    DOTNET_CLI_TELEMETRY_OPTOUT=1 \
    NUGET_PACKAGES=/opt/nuget/packages \
    GOPROXY=off \
    GOFLAGS=-mod=readonly \
    PATH=/opt/go/bin:/opt/dotnet:/opt/kotlin/bin:/opt/venv/bin:/opt/java/openjdk/bin:/opt/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
```

Put `/opt/dotnet` on `PATH` as `dotnet` (a symlink `/usr/local/bin/dotnet` to `/opt/dotnet/dotnet` is simpler: add it in the `RUN ln` line). Remove the `/usr/bin/apt*` and `/usr/bin/dpkg*` deletion only if it breaks nothing. The image still has no package manager.

Check `ldd /opt/dotnet/dotnet` in the final image. Any missing `.so` must come from the base image, not from `apt`.

In `vendor/`, add a `vendorKotlinJars` task that resolves `io.ktor:ktor-client-core`, `io.ktor:ktor-client-cio`, `org.jetbrains.kotlinx:kotlinx-serialization-json`, and `org.jetbrains.kotlin:kotlin-stdlib` at the versions the Kotlin SDK pins (GEN-17) into `build/kotlin-vendor`. Also add `kotlin-test` and `ktor-client-mock` for GEN-28. The image size grows by roughly 300 MB. Report the final size in the PR.

Bump `deploy/docker/toolchain/VERSION` from `1` to `2`.

- [ ] **Step 4: Run it — expect PASS** (the tool-presence step only; the fixture step stays red until Task 3)

Run: `sh deploy/docker/toolchain/test.sh`
Expected: `== go, dotnet, kotlin tools` passes. The rest of the run still fails on `unknown language`.

- [ ] **Step 5: Commit**: `git commit -m "feat(toolchain): add go, .net 8 and kotlin to the image"`

### Task 3: check.sh branches for the three languages

- [ ] **Step 1: Write the failing test**

The Task 1 fixture test. It is still red.

- [ ] **Step 2: Run it — expect FAIL**

Run: `sh deploy/docker/toolchain/test.sh`
Expected: `check.sh: unknown language: go`.

- [ ] **Step 3: Implement**

In `check.sh`, extend the language loop and add three blocks after the Java block and before the `tar -cf "$WORK_DIR/out.tar"` line:

```sh
# in the case statement
    go) want_go=1 ;;
    csharp) want_cs=1 ;;
    kotlin) want_kt=1 ;;
```

Initialise `want_go=0 want_cs=0 want_kt=0` next to `want_ts=0 ...`.

```sh
if [ "$want_go" -eq 1 ]; then
  export GOCACHE="$TMP/go-build" GOPATH="$TMP/gopath" GOTOOLCHAIN=local
  dirs_with go.mod > "$TMP/dirs"
  [ -s "$TMP/dirs" ] || no_project "go vet" go go.mod
  while IFS= read -r d; do
    run_tool gofmt "$d" gofmt -w .
    run_tool "go vet" "$d" go vet ./...
  done < "$TMP/dirs"
fi

if [ "$want_cs" -eq 1 ]; then
  export DOTNET_CLI_HOME="$TMP/dotnet"
  dirs_with '*.csproj' > "$TMP/dirs"
  [ -s "$TMP/dirs" ] || no_project "dotnet build" csharp '*.csproj'
  while IFS= read -r d; do
    run_tool "dotnet restore" "$d" dotnet restore --source /opt/nuget/packages
    run_tool "dotnet format" "$d" dotnet format --no-restore
    run_tool "dotnet build" "$d" dotnet build --no-restore -nologo
  done < "$TMP/dirs"
fi

if [ "$want_kt" -eq 1 ]; then
  dirs_with build.gradle.kts > "$TMP/dirs"
  [ -s "$TMP/dirs" ] || no_project ktlint kotlin build.gradle.kts
  while IFS= read -r d; do
    run_tool ktlint "$d" ktlint --format "**/*.kt"
    (cd "$SRC/$d" && find . -type f -name '*.kt' | sort) > "$TMP/kt"
    [ -s "$TMP/kt" ] || continue
    set --
    while IFS= read -r f; do set -- "$@" "$f"; done < "$TMP/kt"
    run_tool kotlinc "$d" kotlinc -Werror -d "$WORK_DIR/classes/kotlin" -cp "$VENDOR_DIR/kotlin/*" "$@"
  done < "$TMP/dirs"
fi
```

Notes for the implementer:
- `dotnet restore` with `--source /opt/nuget/packages` must succeed offline. The BCL-only SDK has no package references, so the restore is a no-op that writes `obj/`. If `dotnet restore` is refused on the read-only rootfs, set `NUGET_PACKAGES` to `$TMP/nuget` and copy nothing.
- `ktlint --format` exits 0 on a clean tree. Confirm that on the fixture. Use `ktlint --format` only, not `ktlint` plus `--format` in two runs.
- The Kotlin check runs on every `.kt` file. It never passes `build.gradle.kts` to `kotlinc`.

- [ ] **Step 4: Run it — expect PASS**

Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && sh deploy/docker/toolchain/test.sh`
Expected: `PASS`, with twelve lines printed: `gofmt`, `go vet`, `dotnet restore`, `dotnet format`, `dotnet build`, `ktlint`, `kotlinc` and the earlier six. (`dotnet restore` adds one line, so the count is 13; update the `jq` count in Task 1 to 13 and this step's expectation to match.)

- [ ] **Step 5: Commit**: `git commit -m "feat(toolchain): check.sh runs go, csharp and kotlin checks"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-19`.
- [ ] `sh deploy/docker/toolchain/test.sh` prints `PASS` against a built image, and the image runs with `--network none --read-only`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The image size before and after is in the PR description, with the `ldd` check for `/opt/dotnet/dotnet`.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the three `languages.txt` values, the report tool names, and `VERSION` 2.
