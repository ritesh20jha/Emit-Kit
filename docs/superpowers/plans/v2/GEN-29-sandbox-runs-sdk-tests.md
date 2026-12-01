# GEN-29 · Sandbox runs generated SDK tests

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The sandbox runs the generated SDK tests offline. A failing test fails the run with `CHECK_FAILED`, and the failing test output is logged.

**Lane:** SBX · **Depends on:** [GEN-19](GEN-19-toolchain-v2.md), [GEN-26](GEN-26-sdk-tests-ts-py.md), [GEN-27](GEN-27-sdk-tests-java.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-29`

**Spec:** v2 §6.2 (sandbox runs them), §11 · **Flag:** none. The run-time behaviour follows `generate_tests` (CFG-01): tests run only when the run generated test files.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Modify: `deploy/docker/toolchain/check.sh` (test phase, driven by `tests.txt`; runs after `out.tar` is written)
- Modify: `deploy/docker/toolchain/Dockerfile` (vitest in the Node stage, pytest in the venv stage, an offline NuGet feed stage; the Kotlin and JUnit jars come from the vendor stage)
- Modify: `deploy/docker/toolchain/vendor/build.gradle.kts` (`junit-platform-console-standalone` into `vendor`; `kotlin-test-junit5` and `ktor-client-mock-jvm` into GEN-19's `kotlinVendor`)
- Modify: `deploy/docker/toolchain/VERSION` (the only ticket that bumps it for test deps: GEN-19's value plus 1 at merge time, `3` when GEN-19 is already on main)
- Modify: `deploy/docker/toolchain/test.sh` (one passing and one failing test fixture per language, offline)
- Modify: `deploy/docker/toolchain/test/check.bats` and `deploy/docker/toolchain/test/stubs/` (test-phase contract cases with stubs)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/SandboxProperties.java` (default image tag follows `VERSION`) and `.env.example` (the comment naming the default image)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/Tars.java` (`writeInput` writes `tests.txt`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/SyntaxCheckStep.java` (test languages, timeout, and removes the `TestPaths` filter that GEN-26 added)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/WRK07SyntaxCheckTest.java` (add cases), `backend/worker-app/src/test/java/dev/emitkit/worker/sandbox/SandboxPropertiesTest.java` (new, one case)
- Modify: `backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/ToolchainContainer.java` (`check(files, languages, tests)` overload that writes `tests.txt`; its run timeout becomes 300 s)
- Create: `backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/GeneratedTestsRunIT.java`, `.../ToolchainTestVersionsTest.java`

## Interfaces

- **Ownership:** this ticket owns every test-runner dependency in the toolchain image and the `VERSION` bump for them. GEN-26, GEN-27 and GEN-28 change no toolchain file.
- **Consumes:** the image contract from [GEN-19](GEN-19-toolchain-v2.md): `languages.txt` with `typescript|python|java|go|csharp|kotlin`; the report entry shape `{"tool","dir","exitCode","output"}`; the image environment (`GOTOOLCHAIN=local`, `GOPROXY=off`, `CGO_ENABLED=0`, the `DOTNET_*` variables) and the per-run `GOCACHE`, `GOPATH`, `GOMODCACHE`, `DOTNET_CLI_HOME`, `NUGET_PACKAGES` that `check.sh` sets under its `$TMP`; the offline NuGet config `/opt/nuget/nuget.config` whose only source is the folder feed `/opt/nuget/feed` (empty in GEN-19; this ticket fills it); `$VENDOR_DIR/kotlin` (the jars `kotlinc` compiles against) and `$WORK_DIR/classes/kotlin` (its output). From the test generators: the layout in GEN-26, GEN-27, GEN-28 and the pinned versions `TsTests.VITEST_VERSION` (`3.2.4`), `PyTests.PYTEST_VERSION` (`8.4.1`), `JavaTests.JUNIT` (`5.13.4`, platform `1.13.4`), xUnit `2.9.3`, `xunit.runner.visualstudio` `2.8.2`, `Microsoft.NET.Test.Sdk` `17.14.1`, `kotlin-test-junit5` `2.1.0`, `ktor-client-mock-jvm` `3.0.3`. The Dockerfile cannot read Java constants, so it repeats them, and `ToolchainTestVersionsTest` (below) fails when they differ.
- **Produces:**
  - `tests.txt` in `in.tar` (next to `languages.txt`). One language per line, from `typescript`, `python`, `java`, `go`, `csharp`, `kotlin`. It is written when at least one manifest file is a generated test file (the test generators emit them only when `generate_tests` and `SDK_TESTS` are on, so the file set alone decides). A missing `tests.txt` means no test phase.
  - Test files by language, which set the lines of `tests.txt` (paths relative to the run's output dir):
    - `typescript`: `sdk/typescript/test/**`
    - `python`: `sdk/python/tests/**`
    - `java`: `sdk/java/src/test/**`
    - `go`: any `*_test.go` under `sdk/go/`
    - `csharp`: `sdk/csharp/tests/**`
    - `kotlin`: `sdk/kotlin/src/test/**`
  - `report.json` gets one entry per test tool run, with `tool` set to `vitest`, `pytest`, `junit`, `go test`, `dotnet test` or `kotlin test`, and `dir` set to the project directory that ran (`.` for `junit` and `kotlin test`, which scan class directories). A language listed in `tests.txt` with no test directory records one failed entry (`exitCode` 1, tool as above, output `<lang> tests requested but none under src/`).
  - `Tars.writeInput(Path target, Path filesDir, List<String> paths, Set<String> languages, Set<String> tests)`; the existing four-argument form stays and delegates with an empty set. An empty `tests` set writes no `tests.txt`.
  - `SyntaxCheckStep`: the `TestPaths` filter from GEN-26 is removed, so generated test files are sent to the sandbox. A run with `tests.txt` uses `TEST_TIMEOUT = Duration.ofSeconds(300)`, else the existing 180 s. A failed test tool fails the run with `CHECK_FAILED` and message `"{tool} failed in {dir}"` (the existing message shape). The tool's output is logged by the existing `logOutput`, so the failing test names appear in the run log. `SANDBOX_TIMEOUT` is unchanged.
  - `SandboxProperties` default image `emitkit/toolchain:{VERSION}` and `.env.example` follow the bumped `VERSION`; without this the worker would keep running the previous image, which has no test runners.

## Design notes

- **Java runs without Gradle.** The brief asked for `gradle test`. The final image has no Gradle, and adding it would be a large image change. The check phase already compiles test sources into `$WORK_DIR/classes` (`javac -d`), so the test phase runs the JUnit console from the classpath: `java -cp "$WORK_DIR/classes:$VENDOR_DIR/*" org.junit.platform.console.ConsoleLauncher execute --scan-class-path "$WORK_DIR/classes" --exclude-package kotlin --fail-if-no-tests --disable-banner --disable-ansi-colors --details=summary`. (Not `java -jar ... --class-path`: the console's `--class-path` does not expand `*`.) `--exclude-package kotlin` keeps it out of `$WORK_DIR/classes/kotlin`. `--details=summary` prints the failures section, which is what the log needs (the first 200 lines are logged).
- **One JUnit jar.** `junit-platform-console-standalone:1.13.4` bundles the platform, Jupiter 5.13.4 (api, params, engine), opentest4j and apiguardian, so it is the only JUnit jar in `vendor` (it is on the `javac` classpath through `$VENDOR_DIR/*`). Do not also vendor `junit-jupiter-*`: two copies of `org.junit.jupiter.api` on one classpath is a version-skew risk.
- **Kotlin is compiled by the check phase and run the same way.** GEN-19's `kotlinc` step compiles every `*.kt` under the project, tests included, against the jars in `$VENDOR_DIR/kotlin`, so those jars must contain `kotlin-test-junit5` and `ktor-client-mock-jvm` (add them to GEN-19's `kotlinVendor` configuration with `exclude(group = "org.junit.jupiter")` and `exclude(group = "org.junit.platform")`, so JUnit comes only from the standalone jar). The test phase runs `java -cp "$WORK_DIR/classes/kotlin:$VENDOR_DIR/kotlin/*:$VENDOR_DIR/*:$KOTLIN_STDLIB" ... ConsoleLauncher execute --scan-class-path "$WORK_DIR/classes/kotlin" --fail-if-no-tests`, where `KOTLIN_STDLIB` is `kotlin-stdlib.jar` from the compiler's `lib/` directory unless GEN-19 already put it under `$VENDOR_DIR/kotlin`.
- **Offline deps are baked in.** Go and Node tests need no download. vitest (Node stage) and pytest (venv stage) are installed in the image. .NET test packages come from the folder feed `/opt/nuget/feed`, built in a new Dockerfile stage `FROM` the same pinned .NET SDK image GEN-19 copies the SDK from: a seed project that references `xunit`, `xunit.runner.visualstudio` and `Microsoft.NET.Test.Sdk` at the pinned versions is restored with `dotnet restore --packages /feed`, and `/feed` is copied to `/opt/nuget/feed`. The restore output is already in the `<id>/<version>/` layout GEN-19's feed expects. `dotnet test` uses the same `--configfile /opt/nuget/nuget.config` (restore happens in the check phase, `dotnet test --no-restore` follows).
- **Test artifacts never reach `out.tar`.** The test phase runs after `tar -cf out.tar`, because vitest, pytest, dotnet and go write caches and build output next to the sources. `Tars.stage` already ignores unknown names, but the `/work` tmpfs is 512 MiB and the caches count against it. Each language's caches are deleted when its tests finish.

## Tasks

### Task 1: Worker writes tests.txt and raises the timeout

- [ ] **Step 1: Write the failing test**

```java
// WRK07SyntaxCheckTest (add)
@Test void testsPresent_writesTestsTxtAndUsesLongTimeout() {
  // generated files include sdk/typescript/test/pets.test.ts; generate_tests on
  // → captured SandboxRequest.timeout() equals Duration.ofSeconds(300);
  //   input tar contains "tests.txt" with exactly "typescript\n"
}
@Test void generatedTestFilesAreSentToSandbox() {
  // manifest has sdk/typescript/test/pets.test.ts → in.tar contains src/sdk/typescript/test/pets.test.ts
}
@Test void noTestFiles_noTestsTxt() { /* input tar has no tests.txt; timeout 180 s */ }
@Test void testsTxtListsEveryLanguageWithTestFiles() {
  // manifest has sdk/python/tests/test_pets.py, sdk/go/pets_service_test.go, sdk/kotlin/src/test/kotlin/PetsApiTest.kt
  // → tests.txt is "go\nkotlin\npython\n" (sorted; the same TreeSet order as languages.txt)
}
@Test void fourArgWriteInput_stillWritesNoTestsTxt() { /* the old overload delegates with an empty set */ }
// SandboxPropertiesTest (new file)
@Test void defaultImageTagEqualsToolchainVersionFile() {
  // new SandboxProperties(...) default image is "emitkit/toolchain:" + the trimmed content of
  // ../../deploy/docker/toolchain/VERSION (Gradle runs worker-app tests with backend/worker-app as the working dir)
}
@Test void failedTestTool_failsRunWithCheckFailed() {
  // fake sandbox report {"results":[{"tool":"vitest","dir":"sdk/typescript","exitCode":1,"output":"FAIL pets > list"}]}
  // → Fail with ErrorCode.CHECK_FAILED, message "vitest failed in sdk/typescript"; the log holds "FAIL pets > list"
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*WRK07SyntaxCheckTest'`

- [ ] **Step 3: Implement**
  - `Tars.writeInput` takes the `tests` set. When it is not empty, it adds `tests.txt` with one language per line.
  - `SyntaxCheckStep.testLanguagesOf(files, outputDir)` maps paths to languages by the table in **Produces**. It returns the set of languages whose test files are present, and `execute` passes it to `Tars.writeInput`.
  - Choose the timeout from that set: `TEST_TIMEOUT = Duration.ofSeconds(300)` when non-empty, else the existing `TIMEOUT`.
  - The `CHECK_FAILED` path is the existing `failureOf`, so no new failure code is needed.
  - Delete the `TestPaths` filter added by GEN-26 Task 1 (and its WRK07 case `generatedTestFilesAreNotSentToSandbox`, which `generatedTestFilesAreSentToSandbox` replaces). Test files now always reach the sandbox; `tests.txt` decides which of them run. `TestPaths` itself stays in core (GEN-28 and this ticket's mapping use its prefixes).

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): syntax check sends tests.txt when generated tests are present"`

### Task 2: check.sh test phase (stub contract)

- [ ] **Step 1: Write the failing test.** In `deploy/docker/toolchain/test/check.bats` add stubs `test/stubs/{vitest,pytest}` and extend the existing `go`, `dotnet`, `java`, `kotlinc` stubs (GEN-19) to log argv; each stub exits with its own `STUB_<TOOL>_EXIT`. Add cases (each builds an `in.tar` with a project plus a test dir and a `tests.txt`):
  - `typescript` with `test/x.test.ts` and `STUB_VITEST_EXIT=1`: `report.json` has `{"tool":"vitest","dir":"sdk/typescript","exitCode":1}` and `check.sh` still exits 0.
  - `tests.txt` absent: no `vitest`, `pytest`, `junit`, `go test`, `dotnet test` or `kotlin test` entry, and no stub was called.
  - `tests.txt` names `python` but there is no `tests/` dir: one failed `pytest` entry with output `python tests requested but none under src/`.
  - `java`: the stub log shows `-cp <WORK_DIR>/classes:<VENDOR_DIR>/*`, `org.junit.platform.console.ConsoleLauncher`, `--scan-class-path <WORK_DIR>/classes`, `--exclude-package kotlin` and `--fail-if-no-tests`; entry tool `junit`, dir `.`.
  - `kotlin`: the log shows `--scan-class-path <WORK_DIR>/classes/kotlin` and a classpath containing `<VENDOR_DIR>/kotlin/*`.
  - `csharp`: the `dotnet test` call carries `--no-restore`; the project dir is the one under `tests/`.
  - `go`: `go test ./...` runs in each dir with `go.mod` that holds a `*_test.go`.
  - `out.tar` does not hold files the test phase creates: the `pytest` stub writes `src/sdk/python/.pytest_cache/x`, and `tar -tf out.tar` lacks it.
  - An unknown name in `tests.txt` exits 64 (`die`), as `languages.txt` does.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `bats deploy/docker/toolchain/test/check.bats`

- [ ] **Step 3: Implement** the test phase in `check.sh`, after `tar -cf "$WORK_DIR/out.tar"` and before `report.json` is written:
  - Parse `tests.txt` like `languages.txt` into `t_ts t_py t_java t_go t_cs t_kt`; unknown names call `die`. Skip the phase when the file is absent.
  - `typescript`: for each dir from `dirs_with tsconfig.json` that has a `test/` dir, `run_tool vitest "$d" vitest run --no-color`. If no dir qualifies, `no_project`-style entry as in Interfaces.
  - `python`: for each dir from `dirs_with pyproject.toml` that has `tests/`, `run_tool pytest "$d" env PYTHONDONTWRITEBYTECODE=1 python -m pytest -q -p no:cacheprovider --tb=short`.
  - `java`: `run_tool junit . java -cp "$WORK_DIR/classes:$VENDOR_DIR/*" org.junit.platform.console.ConsoleLauncher execute --scan-class-path "$WORK_DIR/classes" --exclude-package kotlin --fail-if-no-tests --disable-banner --disable-ansi-colors --details=summary`. It relies on the Java check having compiled the tests, which it does because `java` is in `languages.txt` whenever `tests.txt` names it.
  - `go`: for each dir from `dirs_with go.mod` that holds a `*_test.go`, `run_tool "go test" "$d" go test ./...` using the `GOCACHE`, `GOPATH` and `GOMODCACHE` that `check.sh` exports (re-create them if GEN-19 removed them after the Go check). The image has `GOPROXY=off` and `CGO_ENABLED=0`.
  - `csharp`: for each dir from `dirs_with '*.csproj'` whose path contains `/tests/`, `run_tool "dotnet test" "$d" dotnet test --no-restore -nologo -m:1 -nodeReuse:false -p:UseSharedCompilation=false`. The check phase restored the project already through the offline config.
  - `kotlin`: `run_tool "kotlin test" . java -cp "$WORK_DIR/classes/kotlin:$VENDOR_DIR/kotlin/*:$VENDOR_DIR/*:$KOTLIN_STDLIB" org.junit.platform.console.ConsoleLauncher execute --scan-class-path "$WORK_DIR/classes/kotlin" --fail-if-no-tests --disable-banner --disable-ansi-colors --details=summary`.
  - Every run goes through `run_tool`, so output and exit codes land in `report.json` as for the check phase. Delete each language's caches after its tests (`rm -rf "$TMP/gocache" "$TMP/nuget"`, and `node_modules/.vite` and `.pytest_cache` under `$SRC`).

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(toolchain): check.sh runs generated SDK tests when tests.txt is present"`

### Task 3: Offline test deps in the image

- [ ] **Step 1: Write the failing check.** In `deploy/docker/toolchain/test.sh` (it runs against a built image with `--network none --read-only --user 10001`, as the existing sections do) add a section `== generated SDK tests` with, for each of the six languages, a tiny fixture project plus one passing test (for example a TypeScript module with `export const one = 1` and `test/one.test.ts` using `import { it, expect } from "vitest"`; a Python `tests/test_one.py`; a Java JUnit 5 class; a Go `one_test.go`; a C# xUnit project under `tests/X.Tests/`; a Kotlin `kotlin.test` class). Run `check.sh` with `tests.txt` naming all six and assert with `jq` that every entry of the test tools (`vitest`, `pytest`, `junit`, `go test`, `dotnet test`, `kotlin test`) has `exitCode` 0. Then flip one assertion in the Python fixture and assert the `pytest` entry has exit code 1 and its output contains the test name. Expect FAIL on the current image (no vitest, pytest, console jar, xUnit feed, kotlin-test jars).

- [ ] **Step 2: Run it — expect FAIL**

  Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && IMAGE=emitkit/toolchain:test deploy/docker/toolchain/test.sh`

- [ ] **Step 3: Implement**
  - `Dockerfile`, Node stage: add `vitest@3.2.4` to the global `npm install -g` (the pinned stage already uses `--prefix /opt/node`).
  - Python stage: add `pytest==8.4.1` to the venv `pip install` (before the `rm -rf pip*` that follows it).
  - `vendor/build.gradle.kts`: add `org.junit.platform:junit-platform-console-standalone:1.13.4` to `vendor`. Add `org.jetbrains.kotlin:kotlin-test-junit5:2.1.0` and `io.ktor:ktor-client-mock-jvm:3.0.3` to GEN-19's `kotlinVendor` configuration, with the two `exclude(group = ...)` rules from the design notes. Do not add anything to `tools` (the `toolJars` task renames every file in it).
  - New Dockerfile stage `nugetfeed` for the xUnit feed as described in the design notes, and `COPY --from=nugetfeed /feed /opt/nuget/feed` in the final stage.
  - Set `VERSION` to GEN-19's value plus 1. Update `SandboxProperties` (`@DefaultValue("emitkit/toolchain:{VERSION}")`) and the `.env.example` comment.
  - All six runners must start as uid 10001 with `--read-only`: if one wants a writable home or cache, point it at `$TMP` in `check.sh` instead of loosening the container.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "build(toolchain): offline vitest, pytest, JUnit, xUnit and kotlin.test"`

### Task 4: Generated tests run in the sandbox for every fixture

- [ ] **Step 1: Write the failing test**

```java
// generators/compile-tests/src/test/java/dev/emitkit/gen/compile/ToolchainTestVersionsTest.java (plain unit test, no Docker)
@Test void dockerfileAndVendorPinsMatchTheGeneratorConstants() {
  // reads deploy/docker/toolchain/Dockerfile and vendor/build.gradle.kts (path ../../../deploy/docker/toolchain from the module dir)
  // asserts: contains "vitest@" + TsTests.VITEST_VERSION, "pytest==" + PyTests.PYTEST_VERSION,
  //   "junit-platform-console-standalone:1.13.4" (platform version of JavaTests.JUNIT 5.13.4),
  //   "xunit" 2.9.3, "xunit.runner.visualstudio" 2.8.2, "Microsoft.NET.Test.Sdk" 17.14.1,
  //   "kotlin-test-junit5:2.1.0", "ktor-client-mock-jvm:3.0.3"
}
// GeneratedTestsRunIT
@ParameterizedTest @MethodSource("fixturesTimesGenerators")   // FixtureSpecs.ALL x [TS_SDK, PY_SDK, JAVA_SDK]
void generatedTestsPassInSandbox(String fixture, GeneratorId gen) {
  // generate with options generateTests=true; run toolchain.check(files, languages, tests) with 300 s;
  // assert every report entry (check phase and test phase) has exitCode 0, and the test tool entry exists:
  //   vitest / pytest / junit for the three generators
}
@Test void aFailingGeneratedTest_isReportedWithItsName() {
  // generate TS tests for petstore, replace one expected path in test/pets.test.ts with "/wrong";
  // the vitest entry has exitCode != 0 and its output contains the test title
}
```

  The Go, C# and Kotlin generators join the `fixturesTimesGenerators` list in [GEN-28](GEN-28-sdk-tests-go-cs-kt.md) (one line each), because those generators exist only once GEN-28's dependencies are on main.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:compile-tests:test --tests '*ToolchainTestVersionsTest' --tests '*GeneratedTestsRunIT'` (the IT is skipped with a reason when the image is missing; pass `-Dcompile-tests.required=true`, as for `CompileAllFixturesIT`, to make the skip a failure)

- [ ] **Step 3: Implement** the IT beside `CompileAllFixturesIT`, reusing `ToolchainContainer` and adding its `tests` overload and the 300 s timeout. `ToolchainTestVersionsTest` needs the three test-generator constants on the compile-tests test classpath: they are already there (it depends on the typescript-sdk, python-sdk and java-sdk modules). Fix any failing generated test by changing its generator's template, not by skipping the fixture.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "test(gen): generated SDK tests pass in the sandbox for every fixture"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-29`. This ticket is the only one that changes `deploy/docker/toolchain/` for test deps.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), the v1 suite, and the toolchain bats cases.
- [ ] The feature is off by default behind `generate_tests` and `SDK_TESTS` (CFG-01): with them off, no test files exist, so no `tests.txt` is written and the check phase is unchanged. `SandboxProperties` and `deploy/docker/toolchain/VERSION` name the same image tag.
- [ ] PR description lists what this ticket **Produces** (the `tests.txt` contract, the report tool names, the 300 s timeout) so [E2E-01](E2E-01-e2e-sources-runs-publishing.md) can start.
