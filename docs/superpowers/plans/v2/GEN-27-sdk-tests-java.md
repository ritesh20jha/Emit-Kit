# GEN-27 · Generated SDK tests: Java

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When `generate_tests` is on, the Java SDK includes JUnit 5 tests that check method, path, query, headers and body of every operation through a fake `java.net.http.HttpClient`, with no network. The toolchain can compile them offline.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md) · **Size budget:** ~500 changed lines (hard limit 1000) · **Branch:** `ticket/gen-27`

**Spec:** v2 §6.2 (Generated tests row) · **Flag:** `SDK_TESTS`, resolved by CFG-01 in the worker into `ctx.options().generateTests()` (project `generate_tests`, default true, AND the flag). The generator reads only that boolean. With it false, output is byte-identical to v1.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/generators/java-sdk/src/main/java/dev/emitkit/gen/javasdk/JavaTests.java`
- Modify: `backend/generators/java-sdk/src/main/java/dev/emitkit/gen/javasdk/JavaSdkGenerator.java`
- Modify: `backend/generators/java-sdk/src/main/resources/templates/java-sdk/build.gradle.kts.mustache` (JUnit `testImplementation` only when tests are on)
- Create: `backend/generators/java-sdk/src/main/resources/templates/java-sdk/FakeHttpClient.java.mustache`, `.../ResourceTest.java.mustache`
- Test: `backend/generators/java-sdk/src/test/java/dev/emitkit/gen/javasdk/JavaSdkTestsTest.java`
- Test: golden sets `backend/generators/java-sdk/src/test/resources/golden/with-tests/{fixture}/` for `petstore`, `auth-schemes`, `pagination`, `multi-tag` (under `golden/`, not counted by `scripts/pr-size.sh`)
- Modify (only if [GEN-32](GEN-32-template-readmes-v1.md) is on main): `templates/java-sdk/README.md` gains rows for `generateTests` and the new templates' tag names

## Interfaces

- **Consumes:** `ctx.options().generateTests()`, `GeneratorOptions.DEFAULTS` and `GeneratorContext.withOptions(...)` (CFG-01); the example-value table from [GEN-26](GEN-26-sdk-tests-ts-py.md) **Produces**; `TestPaths` ([GEN-26](GEN-26-sdk-tests-ts-py.md)); `GeneratedFile`, `FileKind`, `GoldenFiles` (v1, core); `Templates` (v1); `ApiModel` (spec-engine).
- **Produces:**
  - `JavaTests.files(ApiModel, JavaClientView, Templates)` returns the test files. The generator adds them only when `ctx.options().generateTests()` is true.
  - Under `{outputDir}sdk/java/src/test/java/{package path}/`:
    - `FakeHttpClient.java`: `public final class FakeHttpClient extends java.net.http.HttpClient`. `HttpClient` is abstract, so the class implements **every** abstract method or it does not compile: `cookieHandler()`, `connectTimeout()`, `proxy()`, `sslParameters()`, `authenticator()`, `executor()` return `Optional.empty()`; `followRedirects()` returns `Redirect.NEVER`; `sslContext()` returns `null`; `version()` returns `Version.HTTP_1_1`; both `sendAsync` overloads throw `UnsupportedOperationException` (the SDK calls only `send`, see `Client.java.mustache` line ~201).
      - `send(HttpRequest, BodyHandler<T>)` adds the request to `public final List<HttpRequest> requests` and returns a nested `FakeResponse implements HttpResponse<String>` (status from the constructor's `int status`, body `"{}"`, header `content-type: application/json`), cast to `HttpResponse<T>` with `@SuppressWarnings("unchecked")`. The SDK always passes `BodyHandlers.ofString()`.
      - `public static String bodyOf(HttpRequest r)` reads `r.bodyPublisher()` through a `Flow.Subscriber<ByteBuffer>` into a UTF-8 string (`""` when absent).
    - `{Tag}ApiTest.java` per resource group, JUnit 5 (`org.junit.jupiter.api.Test`). Each operation gets `void {operationId}_sendsMethodPathQueryHeadersBody()`.
  - `build.gradle.kts` gains `testImplementation("org.junit.jupiter:junit-jupiter:{JUNIT}")`, `testRuntimeOnly("org.junit.platform:junit-platform-launcher")` and `tasks.test { useJUnitPlatform() }` when tests are on.
  - `public static final String JUNIT = "5.13.4";` in `JavaTests`, owned by this ticket. [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) vendors `junit-jupiter-api`/`-params` 5.13.4 and `junit-platform-console-standalone` 1.13.4 (the matching platform version) into the toolchain.
  - Test assertions use only JUnit's `Assertions` (no AssertJ), so the sandbox classpath needs nothing beyond JUnit and the SDK's Jackson pin.
  - Test files under `src/test/java` are excluded from the sandbox by `TestPaths` (GEN-26), so the `javac` check never compiles them. This ticket changes no toolchain file. [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) lifts the filter and vendors JUnit.

## Tasks

### Task 1: Fake transport and per-tag tests

- [ ] **Step 1: Write the failing test**

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "auth-schemes", "pagination", "multi-tag"})
void testsMatchGolden(String fixture) {
  GoldenFiles.assertMatches(Path.of("src/test/resources/golden/with-tests/" + fixture), testFiles(fixture));
}
@Test void everyOperationHasOneTestMethod() {
  // count "@Test" in src/test/java/**/*ApiTest.java for petstore equals the petstore operation count
}
@Test void testMethodNamesStateTheCheck() {
  // every method name matches ^[a-z][A-Za-z0-9]*_sendsMethodPathQueryHeadersBody$
}
@Test void testsOff_emitsNoTestSourcesAndMatchesV1Golden() {
  // ctx(false) → no path contains "/src/test/"; GoldenFiles.assertMatches("petstore", files) (v1 golden unchanged)
}
@Test void fakeHttpClientImplementsEveryAbstractMethod() {
  // FakeHttpClient.java contains "sendAsync", "cookieHandler", "sslContext", "executor" and "bodyOf("
}
@Test void testFilesAreRecognisedByTestPaths() {
  // every emitted file under sdk/java/src/test/ has TestPaths.isTestFile(relative path) == true
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:java-sdk:test --tests '*JavaSdkTestsTest'`

- [ ] **Step 3: Implement**
  - `JavaTests.JUNIT = "5.13.4"` (see **Produces**). Example values come from GEN-26's table, computed in `JavaTests`.
  - `FakeHttpClient.java.mustache` and `ResourceTest.java.mustache` render with the same view as the SDK's `Client.java.mustache`. The client takes `ClientConfig` with `httpClient(...)` (see `ClientConfig.java.mustache` and `Client.java.mustache`, builder method `httpClient`).
  - Each test builds the client with the fake (`baseUrl` `https://api.example.test`), calls one operation, and asserts on the recorded `HttpRequest`: `method()`, `uri().getRawPath()`, `uri().getRawQuery()` (each query param present), `headers().firstValue(...)` for header params and auth, and `FakeHttpClient.bodyOf(request)` parsed with the SDK's Jackson `ObjectMapper` and compared as a `JsonNode` to the example body.
  - Wire into `JavaSdkGenerator.generate` behind `ctx.options().generateTests()`.
  - Create the golden-tests goldens with `-Dgolden.update=true`. Read every generated test file in the diff before committing.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:java-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): java sdk: generated JUnit tests with a fake HttpClient"`

### Task 2: Build file wiring

- [ ] **Step 1: Write the failing test**

```java
@Test void buildFileDeclaresJUnitWhenTestsOn() {
  // build.gradle.kts contains "org.junit.jupiter:junit-jupiter:" + JavaTests.JUNIT and "useJUnitPlatform()"
}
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
- [ ] Test output is absent when `ctx.options().generateTests()` is false (CFG-01 resolves `generate_tests` and `SDK_TESTS`).
- [ ] PR description lists what this ticket **Produces** (`JavaTests.JUNIT`, the test file layout, `FakeHttpClient` shape) so [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) can vendor JUnit and run them.
