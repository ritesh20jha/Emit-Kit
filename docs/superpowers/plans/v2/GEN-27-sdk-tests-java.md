# GEN-27 · Generated SDK tests: Java

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When `generate_tests` is on, the Java SDK includes JUnit 5 tests that check method, path, query, headers and body of every operation through a fake `java.net.http.HttpClient`, with no network. The toolchain can compile them offline.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md) · **Size budget:** ~500 changed lines (hard limit 1000) · **Branch:** `ticket/gen-27`

**Spec:** v2 §6.2 (Generated tests row) · **Flag:** none on the generator side. The toggle is the `generate_tests` config field from CFG-01 (default true). Output without it is byte-identical to v1.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/generators/java-sdk/src/main/java/dev/emitkit/gen/javasdk/JavaTests.java`
- Modify: `backend/generators/java-sdk/src/main/java/dev/emitkit/gen/javasdk/JavaSdkGenerator.java`
- Modify: `backend/generators/java-sdk/src/main/resources/templates/java-sdk/build.gradle.kts.mustache` (JUnit `testImplementation` only when tests are on)
- Create: `backend/generators/java-sdk/src/main/resources/templates/java-sdk/FakeHttpClient.java.mustache`, `.../ResourceTest.java.mustache`
- Test: `backend/generators/java-sdk/src/test/java/dev/emitkit/gen/javasdk/JavaSdkTestsTest.java`
- Test: golden sets `backend/generators/java-sdk/src/test/resources/golden-tests/{fixture}/` for `petstore`, `auth-schemes`, `pagination`, `multi-tag`

## Interfaces

- **Consumes:** `ctx.options().generateTests()` (`GeneratorOptions`, CFG-01); `TestPaths` ([GEN-26](GEN-26-sdk-tests-ts-py.md)); `GeneratedFile`, `FileKind`, `GoldenFiles` (v1, core); `Templates` (v1); `ApiModel` (spec-engine).
- **Produces:**
  - `JavaTests.files(ApiModel, JavaClientView, Templates)` returns the test files. The generator adds them only when `ctx.options().generateTests()` is true.
  - Under `{outputDir}sdk/java/src/test/java/{package path}/`:
    - `FakeHttpClient.java`: `public final class FakeHttpClient extends java.net.http.HttpClient`. It overrides `send(HttpRequest, HttpResponse.BodyHandler<T>)` and records each request in `public final List<HttpRequest> requests`. Its response comes from `java.util.function.Function<HttpRequest, HttpResponse<String>>`. Only `send` is overridden; the rest of `HttpClient` is not used by the SDK.
    - `{Tag}ApiTest.java` per resource group, JUnit 5 (`org.junit.jupiter.api.Test`). Each operation gets `void {operationId}_sendsMethodPathQueryHeadersBody()`.
  - `build.gradle.kts` gains `testImplementation("org.junit.jupiter:junit-jupiter:{JUNIT}")` and `test { useJUnitPlatform() }` when tests are on. `{JUNIT}` is `JavaTests.JUNIT`, the version GEN-29 vendors into the toolchain.
  - Test files under `src/test/java` are excluded from the sandbox by `TestPaths` (GEN-26), so the `javac` check never compiles them. This ticket changes no toolchain file. [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) lifts the filter and vendors JUnit.

## Tasks

### Task 1: Fake transport and per-tag tests

- [ ] **Step 1: Write the failing test**

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag"})
void testsMatchGolden(String fixture) {
  GoldenFiles.assertMatches(Path.of("src/test/resources/golden-tests/" + fixture), testFiles(fixture));
}
@Test void everyOperationHasOneTestMethod() {
  // count "@Test" in src/test/java/**/*ApiTest.java for petstore equals the petstore operation count
}
@Test void testMethodNamesStateTheCheck() {
  // every method name matches ^[a-z][A-Za-z0-9]*_sendsMethodPathQueryHeadersBody$
}
@Test void withoutTestsNoTestSourcesAndNoJUnitDependency() {
  // ctx(false) → no path contains "/src/test/"; build.gradle.kts has no "junit-jupiter"
}
@Test void buildFileDeclaresJUnitWhenTestsOn() {
  // build.gradle.kts contains "org.junit.jupiter:junit-jupiter:" + JavaTests.JUNIT and "useJUnitPlatform()"
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:java-sdk:test --tests '*JavaSdkTestsTest'`

- [ ] **Step 3: Implement**
  - `JavaTests.JUNIT` is a constant. It must equal the JUnit version GEN-29 vendors.
  - `FakeHttpClient.java.mustache` and `ResourceTest.java.mustache` render with the same view as the SDK's `Client.java.mustache`. The client takes `ClientConfig` with `httpClient(...)` (see `ClientConfig.java.mustache` and `Client.java.mustache`, builder method `httpClient`).
  - Each test builds the client with the fake, calls one operation, and asserts on the recorded `HttpRequest`: `method()`, `uri()` (path and query), `headers()` and body (read through a `BodyPublisher` subscriber or from the view's known example body).
  - Wire into `JavaSdkGenerator.generate` behind `ctx.options().generateTests()`.
  - Create the golden-tests goldens with `-Dgolden.update=true`. Read every generated test file in the diff before committing.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:java-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): java sdk: generated JUnit tests with a fake HttpClient"`

### Task 2: Build file wiring

- [ ] **Step 1: Write the failing test**

```java
@Test void buildFileDeclaresJUnitWhenTestsOn() { /* as above */ }
@Test void buildFileUnchangedWhenTestsOff() { /* byte-equal to the v1 golden build.gradle.kts */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:java-sdk:test --tests '*JavaSdkTestsTest'`

- [ ] **Step 3: Implement** the `{{#generateTests}}` sections in `build.gradle.kts.mustache`. Keep the Jackson pin unchanged.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): java sdk: JUnit wiring in build.gradle.kts when tests are on"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-27`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. No file under `deploy/docker/toolchain/` changes.
- [ ] The feature is off by default behind `generate_tests` (CFG-01). Test output is absent when `ctx.options().generateTests()` is false.
- [ ] PR description lists what this ticket **Produces** (`JavaTests.JUNIT`, the test file layout, `FakeHttpClient` shape) so [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) can vendor JUnit and run them.
