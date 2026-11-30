# GEN-29 · Sandbox runs generated SDK tests

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The sandbox runs the generated SDK tests offline. A failing test fails the run with `CHECK_FAILED`, and the failing test output is logged.

**Lane:** SBX · **Depends on:** [GEN-19](GEN-19-toolchain-v2.md), [GEN-26](GEN-26-sdk-tests-ts-py.md), [GEN-27](GEN-27-sdk-tests-java.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-29`

**Spec:** v2 §6.2 (sandbox runs them), §11 · **Flag:** none. The run-time behaviour follows `generate_tests` (CFG-01): tests run only when the run generated test files.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Modify: `deploy/docker/toolchain/check.sh` (test phase, driven by `tests.txt`)
- Modify: `deploy/docker/toolchain/Dockerfile` (offline vitest and pytest; NuGet test packages in the vendor stage)
- Modify: `deploy/docker/toolchain/vendor/build.gradle.kts` (JUnit 5 api, engine and params jars, the JUnit console standalone jar, kotlin-test-junit5 and ktor-client-mock jars)
- Modify: `deploy/docker/toolchain/VERSION` (the only ticket that bumps it for test deps; set at merge time)
- Modify: `deploy/docker/toolchain/test/check.bats` and `deploy/docker/toolchain/test/stubs/` (test phase cases)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/Tars.java` (`writeInput` writes `tests.txt`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/SyntaxCheckStep.java` (test languages, timeout, and removes the `TestPaths` filter that GEN-26 added)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/WRK07SyntaxCheckTest.java` (add cases)
- Create: `backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/GeneratedTestsRunIT.java`

## Interfaces

- **Ownership:** this ticket owns every test-runner dependency in the toolchain image and the `VERSION` bump for them. GEN-26, GEN-27 and GEN-28 change no toolchain file.
- **Consumes:** the image contract from [GEN-19](GEN-19-toolchain-v2.md) (`languages.txt` with `typescript|python|java|go|csharp|kotlin`, the report entry shape `{"tool","dir","exitCode","output"}`); the test layout from GEN-26, GEN-27 and [GEN-28](GEN-28-sdk-tests-go-cs-kt.md); `JavaTests.JUNIT` and `TestTooling.VITEST` / `TestTooling.PYTEST` constants from those tickets, which this ticket's Dockerfile must match.
- **Produces:**
  - `tests.txt` in `in.tar` (next to `languages.txt`). One language per line, from `typescript`, `python`, `java`, `go`, `csharp`, `kotlin`. Written only when the run has `generate_tests` on and at least one generated file is a test file. A missing `tests.txt` means no test phase.
  - Test files by language, which set the lines of `tests.txt`:
    - `typescript`: `sdk/typescript/test/**`
    - `python`: `sdk/python/tests/**`
    - `java`: `sdk/java/src/test/**`
    - `go`: `sdk/go/**/*_test.go` (or any `*_test.go` under `sdk/go/`)
    - `csharp`: `sdk/csharp/tests/**`
    - `kotlin`: `sdk/kotlin/src/test/**`
  - `report.json` gets one entry per test tool run, with `tool` set to `vitest`, `pytest`, `junit`, `go test`, `dotnet test` or `kotlin test`, and `dir` set to the directory that ran.
  - `Tars.writeInput(Path target, Path filesDir, List<String> paths, Set<String> languages, Set<String> tests)`. An empty `tests` set writes no `tests.txt`.
  - `SyntaxCheckStep`: the `TestPaths` filter from GEN-26 is removed, so generated test files are sent to the sandbox. A run with `tests.txt` uses a 300 s sandbox timeout. A failed test tool fails the run with `CHECK_FAILED` and message `"{tool} failed in {dir}"` (same message shape as the existing tools). The tool's output is logged, so the failing test names appear in the run log. `SANDBOX_TIMEOUT` is unchanged.
  - The `GeneratedTestsRunIT` class: generates every fixture in `FixtureSpecs.ALL` with `generate_tests` on, for each language the generators offer, and expects every test entry in the report to have exit code 0.

## Design notes

- **Java runs without Gradle.** The brief asked for `gradle test`. The final image has no Gradle, and adding it would be a large image change. Instead the test phase runs the JUnit console jar that this ticket vendors: `java -jar $VENDOR_DIR/junit-platform-console-standalone-*.jar --class-path "$WORK_DIR/classes:$VENDOR_DIR/*" --scan-class-path "$WORK_DIR/classes" --fail-if-no-tests`. The check phase already compiles test sources into `$WORK_DIR/classes`, so no second compile is needed.
- **Kotlin is compiled and run the same way.** `kotlinc` compiles the test sources with the vendored `kotlin-test-junit5` and Ktor `MockEngine` jars, then the same JUnit console runs them.
- **Offline deps are baked in.** Go and Node tests need no download. vitest and pytest are installed globally in the image. The .NET test project restores from an offline NuGet cache at `/opt/nuget` (xUnit, Microsoft.NET.Test.Sdk), with `NUGET_PACKAGES` set and `DOTNET_CLI_TELEMETRY_OPTOUT=1`.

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
  - Delete the `TestPaths` filter added by GEN-26 Task 1. Test files now always reach the sandbox; `tests.txt` decides which of them run.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): syntax check sends tests.txt when generated tests are present"`

### Task 2: check.sh test phase

- [ ] **Step 1: Write the failing test.** In `deploy/docker/toolchain/test/check.bats`, add cases that run `check.sh` with a `tests.txt` and a stub project:
  - `typescript` with a `test/x.test.ts` whose stub `vitest` exits 1: report has `{"tool":"vitest","dir":"sdk/typescript","exitCode":1,...}` and the script exits 0.
  - `tests.txt` absent: no `vitest`, `pytest`, `junit`, `go test`, `dotnet test` or `kotlin test` entries.
  - `tests.txt` names a language with no test dirs: one `no_project` style entry with exit code 1.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `bats deploy/docker/toolchain/test/check.bats`

- [ ] **Step 3: Implement** the test phase at the end of `check.sh`, before `tar -cf out.tar`:
  - Only when `[ -f "$WORK_DIR/tests.txt" ]`. Read it with the same loop as `languages.txt`, and reject unknown names with `die`.
  - `typescript`: for each dir from `dirs_with tsconfig.json`, `run_tool vitest "$d" vitest run`.
  - `python`: for each dir from `dirs_with pyproject.toml`, `run_tool pytest "$d" python -m pytest -q`.
  - `java`: `run_tool junit "." java -jar "$VENDOR_DIR"/junit-platform-console-standalone-*.jar --class-path "$WORK_DIR/classes:$VENDOR_DIR/*" --scan-class-path "$WORK_DIR/classes" --fail-if-no-tests`. This needs the javac step to have run; it does when the Java language is also selected.
  - `go`: for each dir with `*_test.go`, `run_tool "go test" "$d" go test ./...`, with `GOPROXY=off GOFLAGS=-mod=mod GOCACHE="$TMP/gocache" GOPATH="$WORK_DIR/gopath"`.
  - `csharp`: for each dir with `*.csproj` under `tests/`, `run_tool "dotnet test" "$d" dotnet test --nologo`, with `DOTNET_CLI_HOME="$TMP"`, `NUGET_PACKAGES=/opt/nuget` and `DOTNET_CLI_TELEMETRY_OPTOUT=1`.
  - `kotlin`: compile test sources with `kotlinc` into `$WORK_DIR/ktest` using the vendored jars, then run the JUnit console on that directory. Tool name `kotlin test`.
  - Each run goes through `run_tool`, so output and exit codes land in `report.json` the same way as the check phase.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(toolchain): check.sh runs generated SDK tests when tests.txt is present"`

### Task 3: Offline test deps in the image

- [ ] **Step 1: Write the failing check.** Add bats cases that run each test tool with no network (`docker run --network none`): `vitest --version`, `python -m pytest --version`, `java -jar /opt/vendor/junit-platform-console-standalone-*.jar --version`, `dotnet --list-sdks` resolving an offline xUnit restore from `/opt/nuget`, and `kotlinc -version`. Expect FAIL on the current image.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && bats deploy/docker/toolchain/test/check.bats`

- [ ] **Step 3: Implement**
  - `Dockerfile` `nodetools` stage: add `vitest@{VITEST}` to the global `npm install -g`. The version is the same constant as `TestTooling.VITEST` (GEN-26).
  - `pytools` stage: add `pytest=={PYTEST}` to the pip install. Same constant as `TestTooling.PYTEST`.
  - `vendor/build.gradle.kts`: add to the `vendor` configuration `junit-jupiter-api`, `junit-jupiter-engine`, `junit-jupiter-params` at `JavaTests.JUNIT`, `junit-platform-console-standalone` at the matching version, `kotlin-test-junit5` and `ktor-client-mock`. Everything goes under `vendor`, not `tools`, because `toolJars` renames every file in `tools`. The `javac` check then compiles generated Java tests against `$VENDOR_DIR/*`.
  - `vendor` stage: an offline NuGet cache for xUnit and Microsoft.NET.Test.Sdk, written to `/opt/nuget`. GEN-19 owns the .NET and Kotlin runtimes; this task adds only the test packages.
  - Bump `VERSION`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "build(toolchain): offline vitest, pytest, JUnit, xUnit and kotlin.test"`

### Task 4: Generated tests run in the sandbox for every fixture

- [ ] **Step 1: Write the failing test**

```java
// generators/compile-tests/src/test/java/dev/emitkit/gen/compile/GeneratedTestsRunIT.java
class GeneratedTestsRunIT {
  @ParameterizedTest @MethodSource("fixtures")   // FixtureSpecs.ALL
  void generatedTestsPassInSandbox(String fixture) {
    // generate with generate_tests on for every language in GeneratorRegistry;
    // run through ToolchainContainer with languages.txt and tests.txt;
    // assert: every report entry in the test phase has exitCode 0
  }
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:compile-tests:test --tests '*GeneratedTestsRunIT'` (skipped with a reason when the image is missing; set `compile-tests.required=true` to make the skip a failure, as `CompileAllFixturesIT` does)

- [ ] **Step 3: Implement** the IT beside `CompileAllFixturesIT`, reusing `ToolchainContainer`. Fix any failing generated test by changing its generator's template, not by skipping the fixture.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "test(gen): generated SDK tests pass in the sandbox for every fixture"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-29`. This ticket is the only one that changes `deploy/docker/toolchain/` for test deps.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), the v1 suite, and the toolchain bats cases.
- [ ] The feature is off by default behind `generate_tests` (CFG-01). With the flag off, no `tests.txt` is written and the check phase is unchanged.
- [ ] PR description lists what this ticket **Produces** (the `tests.txt` contract, the report tool names, the 300 s timeout) so [E2E-01](E2E-01-e2e-sources-runs-publishing.md) can start.
