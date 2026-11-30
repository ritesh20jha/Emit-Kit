# GEN-26 · Generated SDK tests: TypeScript + Python

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When `generate_tests` is on, the TypeScript and Python SDKs include one test file per tag. Each test checks method, path, query, headers and body of every operation against a recorded fake transport, with no network.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/gen-26`

**Spec:** v2 §6.2 (Generated tests row) · **Flag:** `SDK_TESTS`, resolved by CFG-01 in the worker: `ctx.options().generateTests()` is true only when the project's `generate_tests` (default true) is on **and** `SDK_TESTS` is on for the org. The generator reads only that boolean. With the flag off, output is byte-identical to v1.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/generators/core/src/main/java/dev/emitkit/gen/core/TestPaths.java` (decides which output paths are generated tests)
- Test: `backend/generators/core/src/test/java/dev/emitkit/gen/core/TestPathsTest.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/SyntaxCheckStep.java` (generated test files are not sent to the sandbox)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/WRK07SyntaxCheckTest.java` (add one case)
- Create: `backend/generators/typescript-sdk/src/main/java/dev/emitkit/gen/typescriptsdk/TsTests.java`
- Modify: `backend/generators/typescript-sdk/src/main/java/dev/emitkit/gen/typescriptsdk/TypeScriptSdkGenerator.java`
- Modify: `backend/generators/typescript-sdk/src/main/resources/templates/typescript-sdk/package.json.mustache` (test script and devDependency, only when tests are on)
- Create: `backend/generators/typescript-sdk/src/main/resources/templates/typescript-sdk/test-fake-transport.ts.mustache`, `.../test-resource.ts.mustache`
- Create: `backend/generators/python-sdk/src/main/java/dev/emitkit/gen/pythonsdk/PyTests.java`
- Modify: `backend/generators/python-sdk/src/main/java/dev/emitkit/gen/pythonsdk/PythonSdkGenerator.java`
- Modify: `backend/generators/python-sdk/src/main/resources/templates/python-sdk/pyproject.toml.mustache` (pytest extra and `testpaths`, only when tests are on)
- Create: `backend/generators/python-sdk/src/main/resources/templates/python-sdk/conftest.py.mustache`, `.../test_resource.py.mustache`
- Test: `backend/generators/typescript-sdk/src/test/java/dev/emitkit/gen/typescriptsdk/TypescriptSdkTestsTest.java`
- Test: `backend/generators/python-sdk/src/test/java/dev/emitkit/gen/pythonsdk/PythonSdkTestsTest.java`
- Test: golden sets `backend/generators/typescript-sdk/src/test/resources/golden/with-tests/{fixture}/` and `backend/generators/python-sdk/src/test/resources/golden/with-tests/{fixture}/` for `petstore`, `auth-schemes`, `pagination`, `multi-tag` (under `golden/`, so `scripts/pr-size.sh` does not count them)
- Modify (only if [GEN-32](GEN-32-template-readmes-v1.md) is on main): `templates/typescript-sdk/README.md` and `templates/python-sdk/README.md` gain rows for every new tag name (`generateTests` and the test templates' variables), so GEN-32's README check stays green

## Interfaces

- **Consumes:** `GeneratorContext`, `Templates`, `GeneratedFile`, `FileKind`, `GoldenFiles` (v1, core); `ApiModel` (spec-engine); `TsClientView`, `TsNames`, `TsResources` (typescript-sdk), `PyClientView`, `PyResources` (python-sdk); from CFG-01: `GeneratorOptions` with `generateTests()`, `GeneratorOptions.DEFAULTS` (generateTests false) and `GeneratorContext.withOptions(GeneratorOptions)`. Tests build contexts as `new GeneratorContext(".emitkit/", "1.2.3", names, List.of("typescript"), Optional.empty()).withOptions(<options with generateTests on/off>)`.
- **Context:** this ticket adds no `GeneratorContext` component and changes no constructor. It reads `ctx.options().generateTests()` only.
- **Note on GEN-30:** this ticket does not depend on [GEN-30](GEN-30-template-resolver.md). The new test templates render through the generator's existing `TEMPLATES` instance. If [GEN-31](GEN-31-template-overrides-pipeline.md) is already on main (it moves the v1 generators to `Templates.forGenerator(templateName(), ctx.templateOverrides())`), render the new templates through that same per-call instance instead.
- **Produces:**
  - `TestPaths.isTestFile(String outputDirRelativePath)` (`dev.emitkit.gen.core`) returns true for generated test files. The patterns, relative to the output dir, are: `sdk/typescript/test/`, `sdk/python/tests/`, `sdk/java/src/test/`, `sdk/csharp/tests/`, `sdk/kotlin/src/test/` (prefix), and `sdk/go/` with a `_test.go` suffix. [GEN-27](GEN-27-sdk-tests-java.md), [GEN-28](GEN-28-sdk-tests-go-cs-kt.md) and [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) use the same function.
  - Worker rule: `SyntaxCheckStep` drops every manifest entry with `TestPaths.isTestFile` true before it builds `in.tar`. Generated tests are therefore never compiled, linted or formatted by the existing check. [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) removes this filter when it runs the tests.
  - TypeScript files, emitted only when `ctx.options().generateTests()` is true, under `{outputDir}sdk/typescript/`:
    - `test/fake-transport.ts`: `export function fakeFetch(respond?: (call: RecordedCall) => Response): { fetch: typeof fetch; calls: RecordedCall[] }`, where `RecordedCall = { method: string; url: URL; headers: Headers; body: string | null }`.
    - `test/{tag}.test.ts` per resource group, using `vitest` (`import { describe, it, expect } from "vitest"`). Each operation gets `it("{operationId} sends method, path, query, headers and body", ...)`.
    - `package.json`: `"scripts"` gains `"test": "vitest run"` next to the existing scripts, and `devDependencies` gains `"vitest": "<TsTests.VITEST_VERSION>"`. Nothing else in `package.json` changes.
    - `tsconfig.json` is unchanged. Its `include` is `["src"]`, so `tsc` in the sandbox and `npm run build` never compile `test/`.
  - Python files, emitted only when `ctx.options().generateTests()` is true, under `{outputDir}sdk/python/`:
    - `tests/conftest.py`: `def fake_transport(respond=None)` returns `(httpx.MockTransport, calls)`, where `calls` is a list of `RecordedCall` dataclasses (`method: str`, `url: str`, `headers: dict[str, str]`, `body: bytes | None`).
    - `tests/test_{tag}.py` per tag. Each operation gets `def test_{operation_id}_sends_method_path_query_headers_body()`.
    - `pyproject.toml`: `[project.optional-dependencies]` `test = ["pytest==<PyTests.PYTEST_VERSION>"]` and `[tool.pytest.ini_options]` `testpaths = ["tests"]`, `pythonpath = ["."]` (so `import {package}` works from `tests/`).
  - Pinned runner versions, owned by this ticket: `public static final String VITEST_VERSION = "3.2.4";` in `TsTests` and `public static final String PYTEST_VERSION = "8.4.1";` in `PyTests`. [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) installs exactly these versions in the toolchain image.
  - Example values used by every generated test (GEN-28 reuses the same table so all six languages agree): string → `"x"`, integer → `1`, number → `1.5`, boolean → `true`, enum → its first value, `date` → `"2024-01-01"`, `date-time` → `"2024-01-01T00:00:00Z"`, `uuid` → `"00000000-0000-0000-0000-000000000001"`, array → one element, object → its required properties only. Path params use the same values (URL-encoded). This ticket does not use GEN-21's synthesizer (not a dependency).
  - With `generateTests` false, no test file is emitted and output is byte-identical to today's goldens.

## Tasks

### Task 1: Keep generated tests out of the syntax check

- [ ] **Step 1: Write the failing test**

```java
// generators/core: TestPathsTest
@Test void recognisesEachLanguagesTestLayout() {
  assertThat(TestPaths.isTestFile("sdk/typescript/test/pets.test.ts")).isTrue();
  assertThat(TestPaths.isTestFile("sdk/python/tests/test_pets.py")).isTrue();
  assertThat(TestPaths.isTestFile("sdk/java/src/test/java/a/PetsApiTest.java")).isTrue();
  assertThat(TestPaths.isTestFile("sdk/go/pets_service_test.go")).isTrue();
  assertThat(TestPaths.isTestFile("sdk/csharp/tests/Pets.Tests/PetsResourceTests.cs")).isTrue();
  assertThat(TestPaths.isTestFile("sdk/kotlin/src/test/kotlin/PetsResourceTest.kt")).isTrue();
}
@Test void sourceFilesAreNotTests() {
  assertThat(TestPaths.isTestFile("sdk/typescript/src/client.ts")).isFalse();
  assertThat(TestPaths.isTestFile("sdk/go/pets_service.go")).isFalse();
  assertThat(TestPaths.isTestFile("sdk/java/src/main/java/a/Client.java")).isFalse();
}
// worker-app WRK07SyntaxCheckTest (add)
@Test void generatedTestFilesAreNotSentToSandbox() {
  // manifest has sdk/typescript/src/client.ts and sdk/typescript/test/pets.test.ts
  // → the in.tar holds src/sdk/typescript/src/client.ts only; the test file is absent
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.TestPathsTest' :worker-app:test --tests '*WRK07SyntaxCheckTest'`

- [ ] **Step 3: Implement**
  - `TestPaths.isTestFile` with the patterns above. Use `String` prefixes and `endsWith`; no regex.
  - `SyntaxCheckStep.execute`: after `workDir.manifest(runId)`, drop entries whose output-relative path is a test file (use the existing `relativeTo(base, path)`). Use the filtered list for `paths`, `languagesOf` and the staged install. Entries outside the output dir are kept as today.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): generated test paths are kept out of the syntax check"`

### Task 2: TypeScript tests

- [ ] **Step 1: Write the failing test**

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag"})
void testsMatchGolden(String fixture) {
  GoldenFiles.assertMatches(Path.of("src/test/resources/golden/with-tests/" + fixture),
      testFiles(fixture));   // only files whose path contains "/test/" or ends in "package.json"
}
@Test void everyOperationHasOneTest() {
  // petstore: count of "it(\"" lines across test/*.test.ts equals the operation count in FixtureSpecs.load("petstore")
}
@Test void testNamesStateTheCheck() {
  // every it(...) title matches ^\w+ sends method, path, query, headers and body$
}
@Test void buildTsconfigDoesNotIncludeTests() {
  // tsconfig.json content equals the v1 golden tsconfig.json (unchanged)
}
@Test void packageJsonGetsTestScriptAndVitest() {
  // file package.json contains "\"test\": \"vitest run\"" and "\"vitest\": \"" + TsTests.VITEST_VERSION + "\""
}
@Test void testsOff_emitsNoTestFilesAndV1PackageJson() {
  var files = new TypeScriptSdkGenerator().generate(FixtureSpecs.load("petstore"), ctx(false));
  assertThat(files).noneMatch(f -> f.path().contains("/test/"));
  GoldenFiles.assertMatches("petstore", files);            // the unchanged v1 golden
}
@Test void defaultOptions_emitNoTests() {
  // the 5-argument GeneratorContext (GeneratorOptions.DEFAULTS) → no file path contains "/test/"
}
@Test void testFilesAreRecognisedByTestPaths() {
  // every emitted file under sdk/typescript/test/ has TestPaths.isTestFile(relative path) == true
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:typescript-sdk:test --tests '*TypescriptSdkTestsTest'`

- [ ] **Step 3: Implement**
  - `TsTests.VITEST_VERSION = "3.2.4"`, with a comment that GEN-29's toolchain image installs the same version.
  - `TsTests.files(ApiModel, TsClientView, TsNames, Templates)` returns `GeneratedFile`s for `test/fake-transport.ts` and one `test/{group.file()}.test.ts` per resource group.
    - Each test renders one `it(...)` per operation. It builds the request with the client, through the `fetch` option, and checks `calls.get(0)`:
      - `method` equals the spec method.
      - `url.pathname` equals the spec path with each `{param}` filled by the example value.
      - `url.searchParams` contains each query parameter.
      - `headers` contains each header parameter and the auth header when the operation has a security requirement.
      - `body` parses to the example body (JSON) when the operation has a request body.
    - Example values come from the fixed table in **Produces**, computed in `TsTests` (Java) and passed to the template; the templates hold no example logic.
    - The fake response is `new Response("{}", {status: 200, headers: {"content-type": "application/json"}})` (`204` with no body for operations without a success body), so the client's response parsing succeeds without network.
  - `TypeScriptSdkGenerator.generate`: when `ctx.options().generateTests()` is true, append `TsTests.files(...)`. Otherwise add nothing.
  - `package.json.mustache`: add the `test` script and the `vitest` devDependency inside `{{#generateTests}}` sections. Keep the other keys unchanged.
  - Create the `golden/with-tests/` goldens with `-Dgolden.update=true`. Read every generated test file in the diff before committing.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:typescript-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): ts sdk: generated tests with a recorded fake transport"`

### Task 3: Python tests

- [ ] **Step 1: Write the failing test**

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag"})
void testsMatchGolden(String fixture) { /* GoldenFiles.assertMatches(Path.of("src/test/resources/golden/with-tests/" + fixture), testFiles(fixture)) */ }
@Test void conftestDefinesFakeTransportWithoutNetwork() {
  // conftest.py contains "httpx.MockTransport(" and does not contain "httpx.Client()" without transport
}
@Test void pyprojectGetsPytestExtraAndTestpaths() {
  // pyproject.toml contains "test = [\"pytest==" + PyTests.PYTEST_VERSION + "\"]", "testpaths = [\"tests\"]" and "pythonpath = [\".\"]"
}
@Test void testsOff_emitsNoTestFilesAndV1Pyproject() {
  // ctx(false) → no path contains "/tests/"; GoldenFiles.assertMatches("petstore", files) (v1 golden unchanged)
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:python-sdk:test --tests '*PythonSdkTestsTest'`

- [ ] **Step 3: Implement**
  - `PyTests.PYTEST_VERSION = "8.4.1"`, same rule as TypeScript. Example values from the same table.
  - `PyTests.files(...)` returns `tests/conftest.py` and `tests/test_{tag}.py` per tag. Each test function calls the client with `http_client=httpx.Client(transport=transport)` and asserts on the recorded `RecordedCall`.
  - Wire into `PythonSdkGenerator.generate` behind `ctx.options().generateTests()`.
  - `pyproject.toml.mustache`: add the `test` extra and `testpaths` only under `{{#generateTests}}`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:python-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): py sdk: generated tests with httpx MockTransport"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-26`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. With `generateTests` off, every v1 golden is unchanged.
- [ ] No test file is emitted unless `ctx.options().generateTests()` is true (CFG-01 resolves `generate_tests` and the `SDK_TESTS` flag). No toolchain file is changed.
- [ ] Generated test files never reach the sandbox syntax check (`TestPaths` filter in `SyntaxCheckStep`).
- [ ] PR description lists what this ticket **Produces** (`TestPaths`, the test file layout, `TsTests.VITEST_VERSION` / `PyTests.PYTEST_VERSION`, the example-value table) so [GEN-28](GEN-28-sdk-tests-go-cs-kt.md) and [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) can start.
