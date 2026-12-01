# GEN-20 · Compile tests for Go, C#, Kotlin

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `CompileAllFixturesIT` runs the Go, C# and Kotlin SDK generators over every shared fixture and checks each output with the v2 toolchain image.

**Lane:** GEN · **Depends on:** [GEN-14](GEN-14-go-sdk-models.md), [GEN-16](GEN-16-csharp-sdk-models.md), [GEN-18](GEN-18-kotlin-sdk-models.md), [GEN-19](GEN-19-toolchain-v2.md) · **Size budget:** ~300 changed lines (hard limit 1000) · **Branch:** `ticket/gen-20`

**Spec:** v2 §1 exit criterion 2, §11 · **Flag:** none (test-only; no user-visible change)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `backend/generators/compile-tests/build.gradle.kts` (test dependencies on the three SDK modules)
- Modify: `backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/CompileAllFixturesIT.java`
- Test: the same file (it is the test)

## Interfaces

- **Consumes:**
  - From GEN-14: `dev.emitkit.gen.gosdk.GoSdkGenerator` (`GeneratorId.GO_SDK`). Emits `go.mod` per project.
  - From GEN-16: `dev.emitkit.gen.csharpsdk.CSharpSdkGenerator` (`GeneratorId.CSHARP_SDK`). Emits `*.csproj`.
  - From GEN-18: `dev.emitkit.gen.kotlinsdk.KotlinSdkGenerator` (`GeneratorId.KOTLIN_SDK`). Emits `build.gradle.kts`.
  - From GEN-19: `languages.txt` values `go`, `csharp`, `kotlin`; the check.sh report tools.
  - From CFG-01: `GeneratorId.GO_SDK`, `CSHARP_SDK`, `KOTLIN_SDK`; `PackageNames` components `goModulePath`, `nugetPackageId`, `kotlinGroupId`, `kotlinArtifactId` (see the note in the final report: no brief owns this record change; CFG-01 is assumed to add it).
  - `FixtureSpecs.ALL`, `FixtureSpecs.load` (GEN-00 fixtures; `reserved-words` included).
- **Produces:** no new production API. The test asserts, for every `(fixture, generator)` pair, that the generated project is present and every toolchain tool exits 0. Pair names read `"<fixture> / GO_SDK"` and so on, which is what the PR reviewer searches for.

## Tasks

### Task 1: Map the three SDK generators to their toolchain language

- [ ] **Step 1: Write the failing test**

Add to `CompileAllFixturesIT`, as a second test in the same class:

```java
@Test
void everyNewSdkHasAToolchainTarget() {
  assertThat(GENERATORS)
      .contains(GeneratorId.GO_SDK, GeneratorId.CSHARP_SDK, GeneratorId.KOTLIN_SDK);
  assertThat(Target.of(GeneratorId.GO_SDK)).isEqualTo(new Target("go", "go.mod"));
  assertThat(Target.of(GeneratorId.CSHARP_SDK)).isEqualTo(new Target("csharp", ".csproj"));
  assertThat(Target.of(GeneratorId.KOTLIN_SDK)).isEqualTo(new Target("kotlin", "build.gradle.kts"));
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:compile-tests:test --tests 'dev.emitkit.gen.compile.CompileAllFixturesIT.everyNewSdkHasAToolchainTarget'`
Expected: compilation error or assertion failure, because `GO_SDK` and the other ids are not in `GENERATORS` or `Target.of`.

- [ ] **Step 3: Implement**

In `CompileAllFixturesIT`:

0. `backend/generators/compile-tests/build.gradle.kts`: add `testImplementation(project(":generators:go-sdk"))`, `":generators:csharp-sdk"` and `":generators:kotlin-sdk"` (the module names GEN-14, GEN-16 and GEN-18 create; check `backend/settings.gradle.kts`).
1. Add imports: `dev.emitkit.gen.gosdk.GoSdkGenerator`, `dev.emitkit.gen.csharpsdk.CSharpSdkGenerator`, `dev.emitkit.gen.kotlinsdk.KotlinSdkGenerator`.
2. Append to `GENERATORS`: `GeneratorId.GO_SDK, GeneratorId.CSHARP_SDK, GeneratorId.KOTLIN_SDK`.
3. Add to `GENERATORS_BY_ID`: `GeneratorId.GO_SDK, new GoSdkGenerator(), GeneratorId.CSHARP_SDK, new CSharpSdkGenerator(), GeneratorId.KOTLIN_SDK, new KotlinSdkGenerator()`. `Map.of` accepts up to ten pairs; the map then has eight.
4. In `Target.of`, add:

```java
case GO_SDK -> new Target("go", "go.mod");
case CSHARP_SDK -> new Target("csharp", ".csproj");
case KOTLIN_SDK -> new Target("kotlin", "build.gradle.kts");
```

5. In `ctx()`, the language list becomes `List.of("typescript", "python", "java", "go", "csharp", "kotlin")`. Use CFG-01's nine-argument `PackageNames` constructor, so the context becomes `new PackageNames("acme", "petstore-sdk", "petstore", "com.acme", "petstore-sdk", "example.com/petstore", "Acme.Petstore", "com.acme", "petstore-sdk")` (`goModulePath`, `nugetPackageId`, `kotlinGroupId`, `kotlinArtifactId` last). `GeneratorContext` keeps its five-argument constructor (CFG-01), so the `new GeneratorContext(...)` call only changes its language list.

The Java and Kotlin SDK targets both use `build.gradle.kts` as the marker. That is safe here because `CompileAllFixturesIT` runs one generator per case. Do not add the two in one run.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:compile-tests:test --tests 'dev.emitkit.gen.compile.CompileAllFixturesIT.everyNewSdkHasAToolchainTarget'`
Expected: PASS. The full toolchain IT is run in Task 2.

- [ ] **Step 5: Commit**: `git commit -m "test(compile): map go, csharp and kotlin sdks to toolchain targets"`

### Task 2: Run every fixture through the toolchain

- [ ] **Step 1: Write the failing test**

No new test. The existing parameterised `generatedCodePassesChecks` now covers `FixtureSpecs.ALL × {GO_SDK, CSHARP_SDK, KOTLIN_SDK}`. Before the image is built it is skipped. With the image built and `compile-tests.required=true` it must run and fail on any broken output.

- [ ] **Step 2: Run it — expect FAIL**

Run:

```sh
docker build -t emitkit/toolchain:test deploy/docker/toolchain
cd backend && ./gradlew :generators:compile-tests:test -Dcompile-tests.required=true
```

Expected: the first run is slow (one cold container per case; Go, .NET and Kotlin each take tens of seconds). Failures appear for any fixture whose output does not compile. Each failure message names the tool, the directory and the tool output (from `ToolchainContainer`). Fix only generator output that is wrong. Do not weaken assertions.

- [ ] **Step 3: Implement**

Only if a fixture fails for a reason in this ticket's scope: the fix is in the test (fixture selection), never in the check. A failure in a Go, C# or Kotlin generator belongs to GEN-13/14, GEN-15/16 or GEN-17/18. Report it and stop, do not patch the generator here.

For `reserved-words` in particular, `GoSdk`, `CSharp` and `Kotlin` name rules are the generator tickets' job. Expect them to pass.

- [ ] **Step 4: Run it — expect PASS**

Run: the same command as Step 2.
Expected: every `(fixture, generator)` case for the new ids is green. The `ToolchainContainer` report lists the `gofmt`, `go vet`, `dotnet restore`, `dotnet format`, `dotnet build`, `ktlint` and `kotlinc` entries, each exit 0.

- [ ] **Step 5: Commit**: `git commit -m "test(compile): compile go, csharp and kotlin fixtures in the toolchain"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-20`.
- [ ] `./gradlew :generators:compile-tests:test -Dcompile-tests.required=true` is green with the v2 image built.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the test names and the count of `FixtureSpecs.ALL × 3` new cases.
