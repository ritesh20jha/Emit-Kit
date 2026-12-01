# GEN-28 · Generated SDK tests: Go, C#, Kotlin

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When `generate_tests` is on, the Go, C# and Kotlin SDKs include tests in the same shape as the TypeScript and Python tests of [GEN-26](GEN-26-sdk-tests-ts-py.md): one test per operation that checks method, path, query, headers and body against a fake transport, with no network.

**Lane:** GEN · **Depends on:** [GEN-14](GEN-14-go-sdk-models.md), [GEN-16](GEN-16-csharp-sdk-models.md), [GEN-18](GEN-18-kotlin-sdk-models.md), [GEN-26](GEN-26-sdk-tests-ts-py.md), [GEN-20](GEN-20-compile-tests-v2.md), [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) · **Size budget:** ~850 changed lines (hard limit 1000) · **Branch:** `ticket/gen-28`

**Spec:** v2 §6.2 (Generated tests row) · **Flag:** `SDK_TESTS` (with `SDK_GO` / `SDK_CSHARP` / `SDK_KOTLIN` gating the SDKs themselves), resolved by CFG-01 into `ctx.options().generateTests()`. Output with it false is unchanged.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/generators/go-sdk/src/main/java/dev/emitkit/gen/gosdk/GoTests.java`
- Modify: `backend/generators/go-sdk/src/main/java/dev/emitkit/gen/gosdk/GoSdkGenerator.java`, `GoServiceRenderer.java` (exposes the call plan)
- Create: `backend/generators/go-sdk/src/main/resources/templates/go-sdk/service_test.go.mustache` (rendered once per tag as `{tag}_service_test.go`), `.../fake_transport_test.go.mustache`
- Create: `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/CSharpTests.java`
- Modify: `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/CSharpSdkGenerator.java`, `CSharpResourceRenderer.java` (exposes the call plan)
- Create: `backend/generators/csharp-sdk/src/main/resources/templates/csharp-sdk/Tests.csproj.mustache`, `.../FakeHandler.cs.mustache`, `.../ResourceTests.cs.mustache`
- Modify: `backend/generators/csharp-sdk/src/main/resources/templates/csharp-sdk/project.csproj.mustache` (`<Compile Remove="tests/**" />` only when tests are on)
- Create: `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/KotlinTests.java`
- Modify: `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGenerator.java`, `KotlinResourceRenderer.java` (exposes the call plan)
- Create: `backend/generators/kotlin-sdk/src/main/resources/templates/kotlin-sdk/ResourceTest.kt.mustache`
- Modify: `backend/generators/kotlin-sdk/src/main/resources/templates/kotlin-sdk/build.gradle.kts.mustache` (test deps only when tests are on)
- Test: `backend/generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoSdkTestsTest.java`, `backend/generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/CSharpSdkTestsTest.java`, `backend/generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/KotlinSdkTestsTest.java`
- Test: golden sets `src/test/resources/golden/with-tests/{fixture}/` in each of the three modules, for `petstore`, `auth-schemes`, `pagination`, `multi-tag`, `polymorphism`, `enums` (under `golden/`, not counted)
- Modify: `templates/{go-sdk,csharp-sdk,kotlin-sdk}/README.md` (GEN-13/15/17 created them in the GEN-30 format): add rows for `generateTests` and the new templates' tag names

## Interfaces

- **Rule shared with GEN-26:** `TestPaths.isTestFile` covers the Go `_test.go` files, `sdk/csharp/tests/` and `sdk/kotlin/src/test/`. Add no new layout without updating `TestPaths`.

- **Same rules as GEN-26 (read its Interfaces first):** *Operation call plan (reuse, do not recompute)*, *Fake response* (the first 2xx response's example JSON and status; empty body and `204` when none) and *Credentials* (only an operation with exactly one alternative with exactly one bearer, basic or header-API-key scheme passes a credential, with the values `test-token`, `u`/`p`, `test-key`; every other test passes none and asserts none). Each language's resource renderer exposes a package-private `Call` record built while it renders methods, so names, argument order and types come from the renderer:
  - Go: `GoServiceRenderer` (GEN-14) records `(Operation op, String tagType, String method, List<Arg> args)` in the order `ctx`, path params, required query/header params, `body`, `opts`. Values: strings `"x"`, integers `1`, numbers `1.5`, booleans `true`; bodies and `opts` are built by `json.Unmarshal([]byte("<example json>"), &v)` into a variable of the argument's Go type, so one helper covers every type. The test's `ctx` is `context.Background()`.
  - C#: `CSharpResourceRenderer` (GEN-16) records `(Operation op, String tagProperty, String method, List<Arg> args)` for `{Op}Async(...)` (path params, required query, optional params left as default `null` except those with an example, body, `cancellationToken` omitted). Typed arguments (bodies and model-typed parameters) are built with `JsonSerializer.Deserialize<T>("<example json>")!`.
  - Kotlin: `KotlinResourceRenderer` (GEN-18) records `(Operation op, String property, String method, List<Arg> args)`. Typed arguments are built with `Json.decodeFromString<T>("<example json>")` (`kotlinx.serialization.json.Json`).
  Each plan is covered by one test that the generated call names a method present in the generated resource file (as in GEN-26).
- **Union round-trip (all three languages).** Beyond the per-operation checks, each language's test file for the `polymorphism` fixture includes one test `{Union}_roundTripsDiscriminatedUnion` that decodes a JSON object of a discriminated `oneOf` and encodes it back to an equal JSON value (compare as parsed JSON, not as text):
  - Go (GEN-14 wrapper struct with `UnmarshalJSON` / `MarshalJSON`): `json.Unmarshal` into the wrapper, assert the one non-nil option field, `json.Marshal`, compare with `reflect.DeepEqual` on `map[string]any`.
  - C# (GEN-16 `[JsonPolymorphic]` with an order-independent converter): the example JSON puts the discriminator property **last** (`{"name":"x","kind":"cat"}`), deserialises to the abstract record, asserts the derived type, serialises, compares `JsonNode.DeepEquals`.
  - Kotlin (GEN-18 `@JsonClassDiscriminator` sealed interface): decode with `Json.decodeFromString`, assert the variant class, encode, compare `Json.parseToJsonElement`.
  - Numeric types in the examples follow what the generators now emit: Go `int64` and `float64`, C# `long` and `double`, Kotlin `Long` (including `typealias ... = Long` for numeric enums). Enum examples use the enum's first value in its generated type, so `enums` is also used for one numeric-enum round trip per language (`{Enum}_roundTripsNumericEnum`).
  The golden for the with-tests variant of `polymorphism` and `enums` is added to the golden sets (`polymorphism` and `enums` join `petstore`, `auth-schemes`, `pagination`, `multi-tag`), and `everyOperationHasOne...` counts exclude these extra tests.
- **Consumes:** `ctx.options().generateTests()`, `GeneratorOptions.DEFAULTS`, `GeneratorContext.withOptions(...)` (CFG-01); `TestPaths` and the example-value table ([GEN-26](GEN-26-sdk-tests-ts-py.md)); `GoldenFiles`, `GeneratedFile`, `FileKind` (v1, core); the `Templates` instance each generator already renders with (GEN-13/15/17; [GEN-30](GEN-30-template-resolver.md) is on main through GEN-14 → GEN-13). The new templates render through it, so overrides reach them too.
- **Consumes from [GEN-29](GEN-29-sandbox-runs-sdk-tests.md)** (wave 3, merged before this wave-4 ticket): the `TestPaths` filter is gone, so these test files are compiled by the check phase (`go vet`, `dotnet build`, `kotlinc`) and run by the test phase. Use exactly the test package versions GEN-29 vendors: xUnit `2.9.3`, `xunit.runner.visualstudio` `2.8.2`, `Microsoft.NET.Test.Sdk` `17.14.1`; `kotlin-test-junit5` `2.1.0` and `ktor-client-mock` `3.0.3` (GEN-17's Kotlin and Ktor pins).
- **Produces:**
  - Go, when tests are on, under `{outputDir}sdk/go/`: `{tag}_service_test.go` per tag (`package {pkg}`, `func Test{TagType}{Op}SendsMethodPathQueryHeadersBody(t *testing.T)`; the tag type is in the name because all files share one package and two tags may each have an operation of the same name) and `fake_transport_test.go` with `type recordingTransport struct { calls []*http.Request; respond func(*http.Request) *http.Response }` implementing `http.RoundTripper`. Tests use `go test ./...`, no network.
  - C#, when tests are on, under `{outputDir}sdk/csharp/tests/{PackageId}.Tests/`: `{PackageId}.Tests.csproj` (`net8.0`, `IsPackable` false, `PackageReference`s `xunit` 2.9.3, `xunit.runner.visualstudio` 2.8.2, `Microsoft.NET.Test.Sdk` 17.14.1 as exact versions, project reference to `../../{PackageId}.csproj`), `FakeHandler.cs` (`class FakeHandler : HttpMessageHandler` recording `HttpRequestMessage`s and their body strings, read inside `SendAsync` before the content is disposed), and `{Tag}ResourceTests.cs` with `[Fact] public async Task {Op}_SendsMethodPathQueryHeadersBody()`. The test project's `ImplicitUsings` is enabled and it adds `<Using Include="Xunit" />`. A test builds `new {Client}(new ClientOptions { BaseUrl = new Uri("https://api.example.test") }, new HttpClient(handler))`.
  - The SDK's `{PackageId}.csproj` sits in `sdk/csharp/`, and SDK-style projects compile every `**/*.cs` below them, which would pull the tests into the SDK build. When tests are on it gains exactly `<ItemGroup><Compile Remove="tests/**" /></ItemGroup>`; with tests off it is byte-identical to the GEN-15 golden.
  - Kotlin, when tests are on, under `{outputDir}sdk/kotlin/src/test/kotlin/{package path}/`: `{Tag}ResourceTest.kt` with `class {Tag}ResourceTest` and `@Test fun {op}SendsMethodPathQueryHeadersBody()` (`kotlin.test`), using Ktor `MockEngine`. The test builds the client with `HttpClient(MockEngine { request -> ... }) { install(ContentNegotiation) { json() } }` assigned to `ClientConfig.httpClient` (the SDK's `send` serialises bodies through the client's content negotiation, which a caller-supplied client must install; check `Transport.kt` from GEN-17) and `baseUrl = "https://api.example.test"`. `build.gradle.kts` gains `testImplementation("io.ktor:ktor-client-mock:3.0.3")`, `testImplementation(kotlin("test"))` and `tasks.test { useJUnitPlatform() }`. Suspend calls run inside `runBlocking` (`kotlinx-coroutines-core`, already on the classpath through Ktor), so no `kotlinx-coroutines-test` dependency is needed.
  - Every test name states the check, as in GEN-26.

## Tasks

### Task 1: Go tests

- [ ] **Step 1: Write the failing test**

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag", "polymorphism", "enums"})
void goTestsMatchGolden(String fixture) {
  GoldenFiles.assertMatches(Path.of("src/test/resources/golden/with-tests/" + fixture), goTestFiles(fixture));
}
@Test void everyOperationHasOneTest() { /* petstore: count "func Test" in *_test.go equals the operation count */ }
@Test void noTestFilesWhenOff() { /* ctx(false) → no path ends in _test.go; GoldenFiles.assertMatches("petstore", files) still passes */ }
@Test void testFunctionNamesAreUniqueAcrossTags() { /* multi-tag fixture: all "func Test" names across *_test.go are distinct */ }
@Test void callsNameMethodsOfTheGeneratedServices() { /* every "client.{Tag}.{Op}(" in the tests names a method in the generated {tag}_service.go */ }
@Test void testFilesAreRecognisedByTestPaths() { /* every *_test.go path has TestPaths.isTestFile(relative path) true */ }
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
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag", "polymorphism", "enums"})
void csharpTestsMatchGolden(String fixture) { /* GoldenFiles.assertMatches(... golden/with-tests/{fixture}, csharpTestFiles(fixture)) */ }
@Test void testProjectReferencesSdkProject() { /* Tests.csproj contains <ProjectReference Include="..\..\{PackageId}.csproj" /> */ }
@Test void sdkProjectExcludesTestsWhenOn() { /* {PackageId}.csproj contains <Compile Remove="tests/**" /> when on; byte-equal to the GEN-15/16 golden when off */ }
@Test void testProjectPinsVendoredVersions() { /* Tests.csproj contains Version="2.9.3", "2.8.2", "17.14.1" */ }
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
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag", "polymorphism", "enums"})
void kotlinTestsMatchGolden(String fixture) { /* GoldenFiles.assertMatches(... golden/with-tests/{fixture}, kotlinTestFiles(fixture)) */ }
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
- [ ] With `ctx.options().generateTests()` false, no test file is emitted for any of the three languages and every GEN-13…18 golden is unchanged.
- [ ] No file under `deploy/docker/toolchain/` changes; test-runner deps belong to [GEN-29](GEN-29-sandbox-runs-sdk-tests.md). This ticket adds `GO_SDK`, `CSHARP_SDK` and `KOTLIN_SDK` to the generator list of `GeneratedTestsRunIT` (GEN-29; one line each, plus the `compile-tests` module dependencies if GEN-20 is not yet on main), and the IT passes for them with the toolchain image built (`-Dcompile-tests.required=true`). That needs GEN-29 on main, see the cross-ticket note in the review report.
- [ ] PR description lists what this ticket **Produces** (file paths per language, test naming rule) so [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) and [E2E-01](E2E-01-e2e-sources-runs-publishing.md) can run them.
