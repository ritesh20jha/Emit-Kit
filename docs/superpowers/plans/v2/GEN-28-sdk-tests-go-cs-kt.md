# GEN-28 · Generated SDK tests: Go, C#, Kotlin

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When `generate_tests` is on, the Go, C# and Kotlin SDKs include tests in the same shape as the TypeScript and Python tests of [GEN-26](GEN-26-sdk-tests-ts-py.md): one test per operation that checks method, path, query, headers and body against a fake transport, with no network.

**Lane:** GEN · **Depends on:** [GEN-14](GEN-14-go-sdk-models.md), [GEN-16](GEN-16-csharp-sdk-models.md), [GEN-18](GEN-18-kotlin-sdk-models.md), [GEN-26](GEN-26-sdk-tests-ts-py.md) · **Size budget:** ~850 changed lines (hard limit 1000) · **Branch:** `ticket/gen-28`

**Spec:** v2 §6.2 (Generated tests row) · **Flag:** none on the generator side. The toggle is `generate_tests` (CFG-01, default true). Output without it is unchanged.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/generators/go-sdk/src/main/java/dev/emitkit/gen/gosdk/GoTests.java`
- Modify: `backend/generators/go-sdk/src/main/java/dev/emitkit/gen/gosdk/GoSdkGenerator.java`
- Create: `backend/generators/go-sdk/src/main/resources/templates/go-sdk/service_test.go.mustache`, `.../fake_transport_test.go.mustache`
- Create: `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/CSharpTests.java`
- Modify: `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/CSharpSdkGenerator.java`
- Create: `backend/generators/csharp-sdk/src/main/resources/templates/csharp-sdk/Tests.csproj.mustache`, `.../FakeHandler.cs.mustache`, `.../ResourceTests.cs.mustache`
- Create: `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/KotlinTests.java`
- Modify: `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGenerator.java`
- Create: `backend/generators/kotlin-sdk/src/main/resources/templates/kotlin-sdk/ResourceTest.kt.mustache`
- Modify: `backend/generators/kotlin-sdk/src/main/resources/templates/kotlin-sdk/build.gradle.kts.mustache` (test deps only when tests are on)
- Test: `backend/generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoSdkTestsTest.java`, `backend/generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/CSharpSdkTestsTest.java`, `backend/generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/KotlinSdkTestsTest.java`
- Test: golden sets `src/test/resources/golden-tests/{fixture}/` in each of the three modules, for `petstore`, `auth-schemes`, `pagination`, `multi-tag`

## Interfaces

- **Rule shared with GEN-26:** `TestPaths.isTestFile` covers the Go `_test.go` files, `sdk/csharp/tests/` and `sdk/kotlin/src/test/`. Add no new layout without updating `TestPaths`.

- **Consumes:** `ctx.options().generateTests()` (`GeneratorOptions`, CFG-01); `TestPaths` ([GEN-26](GEN-26-sdk-tests-ts-py.md)); the file layout, `RecordedCall`-style request record and `fakeFetch`-style helper names from GEN-26 (`TestTooling` constants pattern); `GoldenFiles`, `GeneratedFile`, `FileKind` (v1, core); `Templates` (v1), and [GEN-30](GEN-30-template-resolver.md) for `Templates.forGenerator(name, ctx.templateOverrides())` if it is on main when this ticket starts. If it is not, use the static `Templates.forGenerator(name)` as GEN-26 does.
- **Produces:**
  - Go, when tests are on, under `{outputDir}sdk/go/`: `service_test.go` per tag (`package {pkg}`, `func Test{Op}SendsMethodPathQueryHeadersBody(t *testing.T)`) and `fake_transport_test.go` with `type recordingTransport struct { calls []*http.Request; respond func(*http.Request) *http.Response }` implementing `http.RoundTripper`. Tests use `go test ./...`, no network.
  - C#, when tests are on, under `{outputDir}sdk/csharp/tests/{PackageId}.Tests/`: `{PackageId}.Tests.csproj` (xUnit, `Microsoft.NET.Test.Sdk`, project reference to `../../{PackageId}.csproj`), `FakeHandler.cs` (`class FakeHandler : HttpMessageHandler` recording `HttpRequestMessage`s), and `{Tag}ResourceTests.cs` with `[Fact] public async Task {Op}_SendsMethodPathQueryHeadersBody()`. The SDK's `{PackageId}.csproj` is unchanged, so `dotnet build` in `sdk/csharp/` still builds only the SDK.
  - Kotlin, when tests are on, under `{outputDir}sdk/kotlin/src/test/kotlin/{package path}/`: `{Tag}ResourceTest.kt` with `class {Tag}ResourceTest` and `@Test fun {op}SendsMethodPathQueryHeadersBody()` (`kotlin.test`), using Ktor `MockEngine`. `build.gradle.kts` gains `testImplementation("io.ktor:ktor-client-mock:{KTOR}")` and `testImplementation(kotlin("test"))`, with `{KTOR}` the Ktor version the SDK already pins.
  - Every test name states the check, as in GEN-26.

## Tasks

### Task 1: Go tests

- [ ] **Step 1: Write the failing test**

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag"})
void goTestsMatchGolden(String fixture) {
  GoldenFiles.assertMatches(Path.of("src/test/resources/golden-tests/" + fixture), goTestFiles(fixture));
}
@Test void everyOperationHasOneTest() { /* petstore: count "func Test" in *_test.go equals the operation count */ }
@Test void noTestFilesWhenOff() { /* ctx(false) → no path ends in _test.go */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:go-sdk:test --tests '*GoSdkTestsTest'`

- [ ] **Step 3: Implement** `GoTests.files(...)` and wire it into `GoSdkGenerator.generate` behind `ctx.options().generateTests()`. The fake transport sets `http.Client{Transport: rt}`, and every test builds the client with `baseURL` pointing at `https://api.example.test`. Read every golden file in the diff before committing.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): go sdk: generated tests with a fake RoundTripper"`

### Task 2: C# tests

- [ ] **Step 1: Write the failing test**

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag"})
void csharpTestsMatchGolden(String fixture) { /* GoldenFiles.assertMatches(... golden-tests/{fixture}, csharpTestFiles(fixture)) */ }
@Test void testProjectReferencesSdkProject() { /* Tests.csproj contains <ProjectReference Include="..\..\{PackageId}.csproj" /> */ }
@Test void sdkProjectUnchangedWhenTestsOn() { /* {PackageId}.csproj byte-equal to the v1 golden */ }
@Test void everyOperationHasOneFact() { /* count "[Fact]" in *ResourceTests.cs equals the operation count */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test --tests '*CSharpSdkTestsTest'`

- [ ] **Step 3: Implement** `CSharpTests.files(...)`. The fake handler is registered with `new HttpClient(new FakeHandler(...))`. Wire it into `CSharpSdkGenerator.generate` behind `ctx.options().generateTests()`. Use the package id from `nuget_package_id` for names, as the SDK does.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: generated xUnit tests with a fake HttpMessageHandler"`

### Task 3: Kotlin tests

- [ ] **Step 1: Write the failing test**

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag"})
void kotlinTestsMatchGolden(String fixture) { /* GoldenFiles.assertMatches(... golden-tests/{fixture}, kotlinTestFiles(fixture)) */ }
@Test void buildFileAddsKtorMockOnlyWhenOn() { /* build.gradle.kts contains "ktor-client-mock" when on; byte-equal to v1 golden when off */ }
@Test void everyOperationHasOneTestFunction() { /* count "@Test" in src/test/kotlin equals the operation count */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test --tests '*KotlinSdkTestsTest'`

- [ ] **Step 3: Implement** `KotlinTests.files(...)` and the `{{#generateTests}}` block in `build.gradle.kts.mustache`. Each test uses `MockEngine { request -> respond(...) }` and calls the resource through the SDK's client config DSL. Wire it into `KotlinSdkGenerator.generate` behind `ctx.options().generateTests()`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: generated kotlin.test tests with Ktor MockEngine"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-28`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `generate_tests` (CFG-01). With the flag off, no test file is emitted for any of the three languages.
- [ ] Generated test files are excluded from the sandbox syntax check by `TestPaths` (GEN-26). No file under `deploy/docker/toolchain/` changes; test-runner deps belong to [GEN-29](GEN-29-sandbox-runs-sdk-tests.md).
- [ ] PR description lists what this ticket **Produces** (file paths per language, test naming rule) so [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) and [E2E-01](E2E-01-e2e-sources-runs-publishing.md) can run them.
