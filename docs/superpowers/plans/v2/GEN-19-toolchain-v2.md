# GEN-19 · Toolchain image v2: Go, .NET, Kotlin

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The toolchain image runs `check.sh` for Go, C# and Kotlin projects with the same contract as TypeScript, Python and Java, fully offline, and also carries the Hono and ajv modules the generated mock server (GEN-23) needs; `test.sh` proves it on one fixture per language.

**Lane:** SBX · **Depends on:** — · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/gen-19`

**Spec:** v2 §6.1 (toolchain image), §6.2 (mock server), §11 · **Flag:** none (image only; the languages are reachable only through `SDK_GO` / `SDK_CSHARP` / `SDK_KOTLIN` in CFG-01)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `deploy/docker/toolchain/Dockerfile` (Go, .NET and Kotlin trees copied in from pinned images or checksummed downloads; Hono and ajv added to the global Node modules; offline NuGet config)
- Create: `deploy/docker/toolchain/nuget.config` (offline NuGet sources: the local feed only)
- Modify: `deploy/docker/toolchain/vendor/build.gradle.kts` (new `kotlinVendor` configuration and `kotlinVendorJars` task)
- Modify: `deploy/docker/toolchain/check.sh` (accepts `go`, `csharp`, `kotlin`)
- Modify: `deploy/docker/toolchain/test.sh` (tool presence, offline Node modules, fixtures and the expected count for the new languages)
- Modify: `deploy/docker/toolchain/test/check.bats`; Create: `deploy/docker/toolchain/test/stubs/{gofmt,go,dotnet,ktlint,kotlinc}` (stub contract cases)
- Modify: `deploy/docker/toolchain/VERSION` (`1` → `2`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/SyntaxCheckStep.java` (`languagesOf` maps `sdk/go/`, `sdk/csharp/`, `sdk/kotlin/`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/SandboxProperties.java` (default image `emitkit/toolchain:2`), `.env.example` (the comment naming the default image)
- Test: `deploy/docker/toolchain/test.sh` (against a built image), `deploy/docker/toolchain/test/check.bats`, `backend/worker-app/src/test/java/dev/emitkit/worker/steps/WRK07SyntaxCheckTest.java`

## Interfaces

- **Consumes:** the SBX-02 `check.sh` contract: `$WORK_DIR/in.tar` with `src/**` and `languages.txt`; `$WORK_DIR/out.tar` and `$WORK_DIR/report.json` out; `record`, `run_tool`, `no_project` and `dirs_with` helpers in `check.sh`. `ToolchainContainer` (compile-tests) and `DockerSandboxRunner` run the image with `--network none --read-only --user 10001`. `SyntaxCheckStep.languagesOf` (worker-app).
- **Produces:**
  - `languages.txt` accepts `go`, `csharp`, `kotlin` in addition to `typescript`, `python`, `java`. Any other value still exits 64.
  - Report entries (`tool` field), per project directory, in this order:

    | Language | Project dirs | Entries |
    |---|---|---|
    | `go` | dirs holding `go.mod` | `gofmt` (`gofmt -l -w .`), `go vet` (`go vet ./...`) |
    | `csharp` | dirs holding `*.csproj` | `dotnet restore` (`dotnet restore --configfile /opt/nuget/nuget.config`), `dotnet format` (`dotnet format --no-restore`), `dotnet build` (`dotnet build --no-restore -nologo -m:1 -nodeReuse:false -p:UseSharedCompilation=false`) |
    | `kotlin` | dirs holding `build.gradle.kts` **and** at least one `*.kt` file | `ktlint` (`ktlint --format "**/*.kt"`), `kotlinc` (all `*.kt` under the dir, out to `$WORK_DIR/classes/kotlin`, classpath = every jar under `$VENDOR_DIR/kotlin`, serialization compiler plugin on) |

    A requested language with no project dir records one failed entry (`exitCode` 1) with tool `go vet`, `dotnet build` or `kotlinc` and output `<lang> requested but no <marker> under src/`, as the existing languages do (markers: `go.mod`, `*.csproj`, `build.gradle.kts with .kt files`).
    The Kotlin rule matters because the Java SDK also has `build.gradle.kts`; a dir with no `.kt` file is never a Kotlin project.
  - Pinned Kotlin SDK dependencies, vendored as jars under `/opt/vendor/kotlin/` (GEN-17 pins the same versions): Kotlin `2.1.0` (compiler and stdlib from the compiler distribution), `io.ktor:ktor-client-core-jvm`, `ktor-client-cio-jvm`, `ktor-client-content-negotiation-jvm`, `ktor-serialization-kotlinx-json-jvm` at `3.0.3`, `org.jetbrains.kotlinx:kotlinx-serialization-json-jvm` `1.7.3`, and their transitive jars except `org.jetbrains.kotlin:*`.
  - Offline NuGet: `/opt/nuget/nuget.config` clears every source and adds only the local feed `/opt/nuget/feed` (a folder in the NuGet v3 layout `<id>/<version>/<id>.<version>.nupkg`, empty in this ticket). Restores extract into a per-run `NUGET_PACKAGES=$TMP/nuget`. GEN-29 adds the xUnit packages by filling `/opt/nuget/feed`; it must restore with the same `--configfile`.
  - Offline Node modules for GEN-23, installed globally next to `commander` and `@modelcontextprotocol/sdk` and resolvable from any `/work` path: `hono@4.6.14`, `@hono/node-server@1.13.7`, `ajv@8.17.1`, `ajv-formats@3.0.1`. GEN-23's generated `package.json` pins exactly these versions. If one of them is not on npm when you implement, pick the nearest older patch and change GEN-23's constants to match in its PR.
  - Image environment (`ENV`): `GOROOT=/opt/go`, `GOTOOLCHAIN=local`, `GOPROXY=off`, `GOSUMDB=off`, `GOFLAGS=-mod=readonly`, `CGO_ENABLED=0`, `DOTNET_ROOT=/opt/dotnet`, `DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1`, `DOTNET_NOLOGO=1`, `DOTNET_CLI_TELEMETRY_OPTOUT=1`, `DOTNET_SKIP_FIRST_TIME_EXPERIENCE=1`, `DOTNET_CLI_WORKLOAD_UPDATE_NOTIFY_DISABLE=1`, `DOTNET_GENERATE_ASPNET_CERTIFICATE=false`, `DOTNET_gcServer=0`, `MSBUILDDISABLENODEREUSE=1`. `check.sh` sets the per-run writable paths (`GOCACHE`, `GOPATH`, `GOMODCACHE`, `DOTNET_CLI_HOME`, `NUGET_PACKAGES`) under its `$TMP`.
  - Unchanged guarantees: the final image runs as uid 10001, works with `--read-only` and `--network none`, and has no `npm`, `pip`, `apt*` or `dpkg*`. `test.sh` keeps checking all of them. The `go` and `dotnet` binaries can fetch packages in principle, so they are locked offline instead: `GOPROXY=off`, and a NuGet config whose only source is the local folder `/opt/nuget/feed`. `test.sh` asserts both.
  - Sandbox limits the checks must fit (`DockerSandboxRunner`): 1 CPU, 1 GiB memory, 256 pids, a 512 MiB `/work` tmpfs (it counts against the 1 GiB), and the `emitkit.sandbox.timeout` of 180 s for the whole run. So `check.sh` deletes each language's build cache as soon as that language is done.
  - `VERSION` is `2`, so CI pushes `ghcr.io/<owner>/emitkit-toolchain:2`. `SandboxProperties` defaults to `emitkit/toolchain:2`.
  - `SyntaxCheckStep.languagesOf`: a path under `{outputDir}` starting `sdk/go/` → `go`, `sdk/csharp/` → `csharp`, `sdk/kotlin/` → `kotlin`.

## Tasks

### Task 1: check.sh branches for the three languages (stub contract)

- [ ] **Step 1: Write the failing test**

Add stubs `test/stubs/gofmt`, `go`, `dotnet`, `ktlint`, `kotlinc`, each a copy of `test/stubs/javac` with its own exit variable (`STUB_GOFMT_EXIT`, `STUB_GO_EXIT`, `STUB_DOTNET_EXIT`, `STUB_KTLINT_EXIT`, `STUB_KOTLINC_EXIT`). Add to `test/check.bats`:

```bash
# make_v2_input: one Go, one C#, one Kotlin project and a Java SDK dir that also has build.gradle.kts.
make_v2_input() {
  local stage=$BATS_TEST_TMPDIR/stage
  rm -rf "$stage"
  mkdir -p "$stage/src/sdk/go" "$stage/src/sdk/csharp" "$stage/src/sdk/kotlin/src/main/kotlin" "$stage/src/sdk/java"
  echo 'module demo' > "$stage/src/sdk/go/go.mod"
  echo '<Project/>' > "$stage/src/sdk/csharp/Demo.csproj"
  echo 'plugins {}' > "$stage/src/sdk/kotlin/build.gradle.kts"
  echo 'fun a() = 1' > "$stage/src/sdk/kotlin/src/main/kotlin/A.kt"
  echo 'plugins {}' > "$stage/src/sdk/java/build.gradle.kts"
  echo 'class Foo {}' > "$stage/src/sdk/java/Foo.java"
  printf '%s\n' "$@" > "$stage/languages.txt"
  tar -cf "$WORK_DIR/in.tar" -C "$stage" src languages.txt
}

@test "go, csharp and kotlin → seven entries in contract order" {
  make_v2_input go csharp kotlin
  run "$CHECK"
  assert_status 0
  jq -e '[.results[] | "\(.tool) \(.dir)"] == ["gofmt sdk/go", "go vet sdk/go", "dotnet restore sdk/csharp", "dotnet format sdk/csharp", "dotnet build sdk/csharp", "ktlint sdk/kotlin", "kotlinc sdk/kotlin"]' "$WORK_DIR/report.json" >/dev/null
}

@test "kotlin skips a build.gradle.kts dir with no .kt files" {
  make_v2_input kotlin
  run "$CHECK"
  [ "$(jq '[.results[] | select(.dir == "sdk/java")] | length' "$WORK_DIR/report.json")" -eq 0 ]
}

@test "kotlinc gets the plugin, -d and every vendored jar joined by colons" {
  mkdir -p "$VENDOR_DIR/kotlin" && touch "$VENDOR_DIR/kotlin/b.jar" "$VENDOR_DIR/kotlin/a.jar"
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  make_v2_input kotlin
  run "$CHECK"
  block kotlinc | grep -Fxq -- "-d"
  block kotlinc | grep -Fxq -- "$WORK_DIR/classes/kotlin"
  block kotlinc | grep -Fxq -- "$VENDOR_DIR/kotlin/a.jar:$VENDOR_DIR/kotlin/b.jar"
  block kotlinc | grep -q -- '^-Xplugin=.*kotlinx-serialization-compiler-plugin\.jar$'
}

@test "dotnet restore uses only the offline config" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  make_v2_input csharp
  run "$CHECK"
  block dotnet | grep -Fxq -- "--configfile"
  block dotnet | grep -Fxq -- "/opt/nuget/nuget.config"
}

@test "go without go.mod → failed go vet entry" {
  make_v2_input go; rm -f "$BATS_TEST_TMPDIR/stage/src/sdk/go/go.mod"
  tar -cf "$WORK_DIR/in.tar" -C "$BATS_TEST_TMPDIR/stage" src languages.txt
  run "$CHECK"
  assert_only_entry "go vet" "go requested but no go.mod under src/"
}

@test "kotlin without .kt files → failed kotlinc entry" {
  make_v2_input kotlin; rm -f "$BATS_TEST_TMPDIR/stage/src/sdk/kotlin/src/main/kotlin/A.kt"
  tar -cf "$WORK_DIR/in.tar" -C "$BATS_TEST_TMPDIR/stage" src languages.txt
  run "$CHECK"
  assert_only_entry kotlinc "kotlin requested but no build.gradle.kts with .kt files under src/"
}
```

`block` reads the stub log. The `dotnet` stub logs all three calls in one block per call; `grep -Fxq` on the whole log is enough.

- [ ] **Step 2: Run it — expect FAIL**

Run: `bats deploy/docker/toolchain/test/check.bats`
Expected: the new cases fail; `check.sh` exits 64 with `unknown language: go`. The existing cases still pass.

- [ ] **Step 3: Implement**

In `check.sh`, update the header comment (`one of typescript|python|java|go|csharp|kotlin per line`). Initialise `want_go=0 want_cs=0 want_kt=0` next to `want_ts=0 ...`, and add to the `case`:

```sh
    go) want_go=1 ;;
    csharp) want_cs=1 ;;
    kotlin) want_kt=1 ;;
```

After the Java block, before `tar -cf "$WORK_DIR/out.tar"`:

```sh
if [ "$want_go" -eq 1 ]; then
  export GOCACHE="$TMP/go-build" GOPATH="$TMP/gopath" GOMODCACHE="$TMP/gopath/pkg/mod"
  dirs_with go.mod > "$TMP/dirs"
  [ -s "$TMP/dirs" ] || no_project "go vet" go go.mod
  while IFS= read -r d; do
    run_tool gofmt "$d" gofmt -l -w .
    run_tool "go vet" "$d" go vet ./...
  done < "$TMP/dirs"
  rm -rf "$TMP/go-build" "$TMP/gopath"   # the stdlib build cache is tens of MiB of the 512 MiB /work tmpfs
fi

if [ "$want_cs" -eq 1 ]; then
  export DOTNET_CLI_HOME="$TMP/dotnet" NUGET_PACKAGES="$TMP/nuget"
  dirs_with '*.csproj' > "$TMP/dirs"
  [ -s "$TMP/dirs" ] || no_project "dotnet build" csharp '*.csproj'
  while IFS= read -r d; do
    run_tool "dotnet restore" "$d" dotnet restore --configfile /opt/nuget/nuget.config
    run_tool "dotnet format" "$d" dotnet format --no-restore
    run_tool "dotnet build" "$d" dotnet build --no-restore -nologo -m:1 -nodeReuse:false -p:UseSharedCompilation=false
    rm -rf "$SRC/$d/bin" "$SRC/$d/obj"   # build output stays out of out.tar
  done < "$TMP/dirs"
  rm -rf "$TMP/dotnet" "$TMP/nuget"
fi

if [ "$want_kt" -eq 1 ]; then
  : > "$TMP/ktdirs"
  dirs_with build.gradle.kts > "$TMP/dirs"
  while IFS= read -r d; do
    [ -n "$(cd "$SRC/$d" && find . -type f -name '*.kt' | head -1)" ] && echo "$d" >> "$TMP/ktdirs"
  done < "$TMP/dirs"
  [ -s "$TMP/ktdirs" ] || no_project kotlinc kotlin "build.gradle.kts with .kt files"
  kt_cp=$(find "$VENDOR_DIR/kotlin" -type f -name '*.jar' 2>/dev/null | sort | paste -sd: -)
  mkdir -p "$WORK_DIR/classes/kotlin"
  while IFS= read -r d; do
    run_tool ktlint "$d" ktlint --format "**/*.kt"
    (cd "$SRC/$d" && find . -type f -name '*.kt' | sort) > "$TMP/kt"
    set --
    while IFS= read -r f; do set -- "$@" "$f"; done < "$TMP/kt"
    JAVA_OPTS="-Xss2m -Xmx512m -XX:+UseSerialGC" \
      run_tool kotlinc "$d" kotlinc -Xplugin="${KOTLIN_HOME:-/opt/kotlin}/lib/kotlinx-serialization-compiler-plugin.jar" \
        -d "$WORK_DIR/classes/kotlin" -cp "$kt_cp" "$@"
  done < "$TMP/ktdirs"
fi
```

Notes:
- `kotlinc` does not expand `*` in a classpath (unlike `javac`), hence the explicit colon-joined list.
- `JAVA_OPTS` caps kotlinc's heap at 512 MiB, which leaves room for the `/work` tmpfs inside the sandbox's 1 GiB memory limit. A variable assignment in front of a shell function call reaches the command inside it in `sh` (dash); the Task 1 bats case does not need it, the fixture run proves it. `-XX:+UseSerialGC` keeps the thread count low for the 256-pid limit. `-m:1`, `-nodeReuse:false` and `UseSharedCompilation=false` do the same for MSBuild: no node or compiler server processes outlive the build.
- `gofmt -l -w .` both rewrites and lists files; `gofmt -l` alone never fails, so it is not a check by itself.
- `kotlinc` and `ktlint` are file names on `PATH`; the bats stubs stand in for them.

- [ ] **Step 4: Run it — expect PASS**

Run: `bats deploy/docker/toolchain/test/check.bats`
Expected: all cases pass, old and new.

- [ ] **Step 5: Commit**: `git commit -m "feat(toolchain): check.sh runs go, csharp and kotlin checks"`

### Task 2: Install Go, .NET, Kotlin and the offline Node modules in the image

- [ ] **Step 1: Write the failing test**

In `test.sh`, extend the `== tools` line so it also requires the new tools, and add an offline module check:

```sh
echo "== tools"
run 'tsc -v && ruff --version && javac -version && prettier --version && google-java-format --version >/dev/null 2>&1 && python -c "import httpx, pydantic" && node -e "require(\"commander\"); require(\"@modelcontextprotocol/sdk/server/mcp.js\")" && go version && dotnet --list-sdks | grep -q "^8\." && kotlinc -version 2>&1 | grep -q "2\.1\.0" && ktlint --version && ls /opt/kotlin/lib/kotlinx-serialization-compiler-plugin.jar && ldd /opt/dotnet/dotnet | grep -v "not found" >/dev/null && ! ldd /opt/dotnet/dotnet | grep -q "not found" && id -u' | tail -1 | grep -qx 10001

echo "== offline node modules for the mock server"
run 'cd /work && node --input-type=module -e "await import(\"hono\"); await import(\"@hono/node-server\"); await import(\"ajv\"); await import(\"ajv-formats\")"'

echo "== go and dotnet are locked offline"
run 'test "$(go env GOPROXY)" = off && dotnet nuget list source --configfile /opt/nuget/nuget.config | grep -q emitkit-offline && ! dotnet nuget list source --configfile /opt/nuget/nuget.config | grep -qi nuget.org && test -d /opt/nuget/feed'
```

Keep the `== no package managers` block exactly as it is.

- [ ] **Step 2: Run it — expect FAIL**

Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && bash deploy/docker/toolchain/test.sh`
Expected: FAIL at `== tools` (`go: not found`).

- [ ] **Step 3: Implement**

`Dockerfile`. Add `# syntax=docker/dockerfile:1.7` as the first line (needed for `ADD --checksum`). Then:

1. `nodetools` stage: append `hono@4.6.14 @hono/node-server@1.13.7 ajv@8.17.1 ajv-formats@3.0.1` to the existing `npm install -g --prefix /opt/node` line. Nothing else changes; the final stage already copies `/opt/node` and links `/node_modules`.
2. New `kotlintool` stage (no package manager needed: the JDK's `jar` tool unpacks the zip):

```dockerfile
FROM eclipse-temurin:21.0.9_10-jdk-jammy AS kotlintool
ARG KOTLIN_VERSION=2.1.0
ARG KTLINT_VERSION=1.5.0
ADD --checksum=sha256:<from the v2.1.0 release page> https://github.com/JetBrains/kotlin/releases/download/v${KOTLIN_VERSION}/kotlin-compiler-${KOTLIN_VERSION}.zip /tmp/kotlinc.zip
ADD --checksum=sha256:<sha256 of the 1.5.0 ktlint asset> --chmod=0755 https://github.com/pinterest/ktlint/releases/download/${KTLINT_VERSION}/ktlint /opt/tools/ktlint
RUN cd /opt && jar xf /tmp/kotlinc.zip && mv /opt/kotlinc /opt/kotlin && chmod 0755 /opt/kotlin/bin/* && rm /tmp/kotlinc.zip
```

   Take each SHA-256 from the release page or by downloading the asset once and running `sha256sum`. Do not commit a placeholder.
3. `nuget.config` (new file in the build context):

```xml
<?xml version="1.0" encoding="utf-8"?>
<configuration>
  <packageSources>
    <clear />
    <add key="emitkit-offline" value="/opt/nuget/feed" />
  </packageSources>
</configuration>
```

4. `vendor/build.gradle.kts`: add a second configuration and task. The `-jvm` coordinates are plain JVM modules; the attributes make Gradle pick the JVM runtime variant of their multiplatform transitives (coroutines, kotlinx-io):

```kotlin
val ktorVersion = "3.0.3"          // same pins as GEN-17's build.gradle.kts.mustache
val serializationVersion = "1.7.3"

val kotlinVendor by configurations.creating {
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java), "jvm")
    }
    exclude(group = "org.jetbrains.kotlin") // kotlinc 2.1.0 supplies its own stdlib
}

dependencies {
    kotlinVendor("io.ktor:ktor-client-core-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-client-cio-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-client-content-negotiation-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-serialization-kotlinx-json-jvm:$ktorVersion")
    kotlinVendor("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:$serializationVersion")
}

tasks.register<Copy>("kotlinVendorJars") {
    from(kotlinVendor)
    into(layout.buildDirectory.dir("kotlin-vendor"))
}
```

   The `vendor` stage `RUN` becomes `gradle --no-daemon -q vendorJars toolJars kotlinVendorJars`. Kotlin jars live in `build/kotlin-vendor`, not `build/vendor`, so `javac -cp /opt/vendor/*` does not see them.
5. Final stage additions, after the existing `COPY --from=...` lines:

```dockerfile
# Go 1.23: stdlib only (the generated Go SDK has no requires). Pin the full 1.23.x tag by digest.
COPY --from=golang:1.23.<x>-bookworm@sha256:<digest> /usr/local/go /opt/go
# .NET 8 SDK. Invariant globalization, so no ICU. The SDK's packs/ hold the net8.0 targeting pack.
COPY --from=mcr.microsoft.com/dotnet/sdk:8.0.<x>-bookworm-slim@sha256:<digest> /usr/share/dotnet /opt/dotnet
COPY --from=kotlintool /opt/kotlin /opt/kotlin
COPY --from=kotlintool /opt/tools/ktlint /usr/local/bin/ktlint
COPY --from=vendor /src/build/kotlin-vendor /opt/vendor/kotlin
COPY nuget.config /opt/nuget/nuget.config
```

   In the existing `RUN ln -s ...` line add `&& ln -s /opt/dotnet/dotnet /usr/local/bin/dotnet && mkdir -p /opt/nuget/feed`. Keep the deletion of `pip*`, `setuptools*`, `wheel*`, `/usr/bin/apt*` and `/usr/bin/dpkg*`: the shared libraries .NET needs (`libstdc++6`, `libgcc-s1`, `zlib1g`, `libssl3`) are already in the Python base image and stay. If `ldd /opt/dotnet/dotnet` shows a missing library, copy that one `.so` from the SDK image; never add `apt`.
   Extend `ENV` with every variable in Interfaces, `KOTLIN_HOME=/opt/kotlin`, and `PATH=/opt/go/bin:/opt/kotlin/bin:/opt/venv/bin:/opt/java/openjdk/bin:/opt/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin`.
6. Update the header comment of `Dockerfile` (Go, .NET, Kotlin, Hono) and of `test.sh`.

- [ ] **Step 4: Run it — expect PASS** (tools and modules only; the fixture step still uses the old fixtures)

Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && bash deploy/docker/toolchain/test.sh`
Expected: `== tools`, `== offline node modules` and `== no package managers` pass; the run prints `PASS` with the six existing entries.

- [ ] **Step 5: Commit**: `git commit -m "feat(toolchain): add go 1.23, .net 8, kotlin 2.1 and the mock server modules"`

### Task 3: Real fixtures for every language, offline

- [ ] **Step 1: Write the failing test**

Extend the `== check.sh contract with fixtures` section of `test.sh`. Keep the TypeScript, Python and Java fixtures, with two changes: give the Java fixture a `pom.xml` (`echo '<project/>' > "$WORK/stage/src/java/pom.xml"`), because once the Kotlin dir adds a `build.gradle.kts` the Java block no longer falls back to `.`; and append to the TypeScript fixture's `index.ts` the exact import pattern GEN-23 generates:

```ts
import { Hono } from "hono";
import { serve } from "@hono/node-server";
import AjvModule from "ajv";
import addFormatsModule from "ajv-formats";

const Ajv = AjvModule.default;
const ajv = new Ajv({ allErrors: true, strict: false });
addFormatsModule.default(ajv);
export const app = new Hono();
export const start: typeof serve = serve;
export const valid: boolean = ajv.validate({ type: "string", format: "uuid" }, "x");
```

Add:

```sh
mkdir -p "$WORK/stage/src/go" "$WORK/stage/src/cs" "$WORK/stage/src/kt/src/main/kotlin/demo"
printf 'module example.com/demo\n\ngo 1.23\n' > "$WORK/stage/src/go/go.mod"
printf 'package demo\n\nimport (\n\t"context"\n\t"net/http"\n)\n\nfunc Get(ctx context.Context) (*http.Request, error) {\n\treturn http.NewRequestWithContext(ctx, http.MethodGet, "http://x", nil)\n}\n' > "$WORK/stage/src/go/client.go"
cat > "$WORK/stage/src/cs/Demo.csproj" <<'EOF'
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
    <Nullable>enable</Nullable>
  </PropertyGroup>
</Project>
EOF
cat > "$WORK/stage/src/cs/Pet.cs" <<'EOF'
using System.Text.Json;

namespace Demo;

public sealed record Pet(string Name)
{
    public static string Encode(Pet pet) => JsonSerializer.Serialize(pet);
}
EOF
printf 'plugins { kotlin("jvm") version "2.1.0" }\n' > "$WORK/stage/src/kt/build.gradle.kts"
cat > "$WORK/stage/src/kt/src/main/kotlin/demo/Demo.kt" <<'EOF'
package demo

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Pet(
    val name: String,
)

fun client(): HttpClient =
    HttpClient(CIO) {
        install(ContentNegotiation) { json(Json) }
    }

fun encode(pet: Pet): String = Json.encodeToString(Pet.serializer(), pet)
EOF
printf 'typescript\npython\njava\ngo\ncsharp\nkotlin\n' > "$WORK/stage/languages.txt"
```

`Pet.serializer()` only compiles when the serialization plugin ran, so the fixture proves the plugin is wired. Replace the count check with thirteen entries (TypeScript 2, Python 2, Java 2, Go 2, C# 3, Kotlin 2):

```sh
jq -e '(.results | length == 13) and all(.results[]; .exitCode == 0)' "$WORK/report.json" >/dev/null || {
```

The fixture run already uses `--network none --read-only --user 10001`; keep those flags. After the fixture run, add the offline proof for NuGet: a project that asks for a package the local feed does not hold must fail at once (NU1101), not hang on a network lookup.

```sh
echo "== dotnet restore never reaches for the network"
mkdir -p "$WORK/nuget-neg" && chmod 777 "$WORK/nuget-neg"
printf '<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup><ItemGroup><PackageReference Include="Newtonsoft.Json" Version="13.0.3" /></ItemGroup></Project>\n' > "$WORK/nuget-neg/Neg.csproj"
out=$(docker run --rm --network none --read-only --user 10001 -v "$WORK/nuget-neg:/w" --tmpfs /tmp --entrypoint sh "$IMAGE" \
  -c 'cd /w && NUGET_PACKAGES=/tmp/nuget DOTNET_CLI_HOME=/tmp/dotnet timeout 60 dotnet restore --configfile /opt/nuget/nuget.config' 2>&1) && {
  echo "FAIL: restore of a missing package succeeded" >&2; exit 1; }
echo "$out" | grep -q NU1101 || { echo "$out" >&2; echo "FAIL: expected NU1101 from the empty local feed" >&2; exit 1; }
```

This is also the contract GEN-29 relies on: its xUnit packages must be added to `/opt/nuget/feed`, and after that the real fixture restores them with no network.

- [ ] **Step 2: Run it — expect FAIL**

Run: `bash deploy/docker/toolchain/test.sh`
Expected: FAIL only if the image or `check.sh` is wrong; on a correct Task 2 image this is the first real offline compile. Fix the image until it passes. If `ktlint --format` reports an unfixable issue in the fixture, fix the fixture, not the flags.

- [ ] **Step 3: Implement**

Only what Step 2 exposes. Typical causes: `dotnet restore` trying the network (the `--configfile` must be the only config: check `dotnet nuget list source --configfile /opt/nuget/nuget.config`), a missing transitive jar (`kotlinc` "unresolved reference" or "cannot access class"; add the artifact to `kotlinVendor`), or the plugin jar name differing in the 2.1.0 zip (`ls /opt/kotlin/lib/*serialization*`; update `check.sh` and the bats case together).

- [ ] **Step 4: Run it — expect PASS**

Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && bash deploy/docker/toolchain/test.sh && bats deploy/docker/toolchain/test/check.bats`
Expected: `PASS` with thirteen `tool dir exit=0` lines, and every bats case green.

- [ ] **Step 5: Commit**: `git commit -m "test(toolchain): offline go, csharp and kotlin fixtures"`

### Task 4: Worker sends the new languages; image version 2

- [ ] **Step 1: Write the failing test**

Add to `WRK07SyntaxCheckTest`, next to `languagesOfJavaCliAndMcpFiles_areListed`:

```java
@Test
void languagesOfGoCsharpAndKotlinFiles_areListed() throws Exception {
  workDir.write(runId, "generation-2", List.of(
      new GeneratedFile(".emitkit/sdk/go/client.go", "package x\n", FileKind.GENERATED),
      new GeneratedFile(".emitkit/sdk/csharp/Acme.csproj", "<Project/>\n", FileKind.GENERATED),
      new GeneratedFile(".emitkit/sdk/kotlin/build.gradle.kts", "plugins {}\n", FileKind.GENERATED)));
  Path out = outTar(Map.of());
  String report = report("{\"tool\":\"go vet\",\"dir\":\"sdk/go\",\"exitCode\":0,\"output\":\"\"}");
  FakeRunner runner = new FakeRunner(req -> new SandboxResult(out, report, false));

  step(runner).execute(context());

  assertThat(runner.sent).containsEntry(Tars.LANGUAGES, "csharp\ngo\nkotlin\n");
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.WRK07SyntaxCheckTest'`
Expected: FAIL; the files map to no language, so the step skips the sandbox.

- [ ] **Step 3: Implement**

- `SyntaxCheckStep.languagesOf`: add `else if` branches for `sdk/go/` → `go`, `sdk/csharp/` → `csharp`, `sdk/kotlin/` → `kotlin`, and update the Javadoc. Do not map `sdk/typescript-react-query/` (the image has no React Query types; GEN-24 checks it in compile-tests only).
- `deploy/docker/toolchain/VERSION`: `2`.
- `SandboxProperties`: `@DefaultValue("emitkit/toolchain:2")`. `.env.example`: the comment becomes `The default image is emitkit/toolchain:2.`

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.WRK07SyntaxCheckTest' --tests 'dev.emitkit.worker.sandbox.*'`
Expected: PASS.

Also time the thirteen-entry fixture run from Task 3 with the sandbox limits (`docker run --cpus 1 --memory 1g --pids-limit 256 --tmpfs /work:rw,size=512m,uid=10001 ...`) and put the wall-clock and peak memory in the PR description. The whole run must finish inside the 180 s `emitkit.sandbox.timeout`; a real SDK run holds one project per language, so it is lighter than the fixture. If the fixture alone needs more than 150 s, raise the `SandboxProperties` default to `240s` (it must stay under `SandboxSweeper.MAX_RUN`) and say so in the PR.

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): send go, csharp and kotlin to the v2 toolchain image"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-19`.
- [ ] `bash deploy/docker/toolchain/test.sh` prints `PASS` (thirteen entries) against an image built from this branch, and `bats deploy/docker/toolchain/test/check.bats` is green.
- [ ] CI is green, including the `Toolchain` workflow (image build, `test.sh`, `CompileAllFixturesIT` for the v1 generators), `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The PR description gives the image size before and after, the pinned versions and digests, and the `ldd /opt/dotnet/dotnet` output.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the three `languages.txt` values, the report tool names and order, the vendored Kotlin and Node versions, the offline NuGet layout, and `VERSION` 2.
