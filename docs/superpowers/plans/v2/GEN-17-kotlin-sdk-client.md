# GEN-17 · Kotlin SDK: build, client, errors

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `KotlinSdkGenerator` (`KOTLIN_SDK`) emits the Gradle build, the Ktor-based client with a config DSL, `ApiException`, the shared `send` transport and the user-owned `custom/` stub, byte-stable and matching goldens; it is registered in the worker like the v1 generators.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-17`

**Spec:** v2 §6.1 (Kotlin row) · **Flag:** `SDK_KOTLIN` (enforced by CFG-01; the generator has no flag check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create (module): `backend/generators/kotlin-sdk/build.gradle.kts`, `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/{KotlinSdkGenerator,KotlinClientView,package-info}.java`
- Create (templates): `backend/generators/kotlin-sdk/src/main/resources/templates/kotlin-sdk/{build.gradle.kts,settings.gradle.kts,client.kt,client-config.kt,api-exception.kt,transport.kt,custom.kt,README.md}.mustache`
- Create (test): `backend/generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGeneratorTest.java`; goldens under `src/test/resources/golden/{fixture}/`
- Modify: `backend/settings.gradle.kts` (add `"generators:kotlin-sdk"`), `backend/worker-app/build.gradle.kts` (add the dependency), `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (add `new KotlinSdkGenerator()`)
- Modify: `backend/spec-engine/src/main/java/dev/emitkit/spec/naming/Language.java` (add `KOTLIN`), `ReservedWords.java` (Kotlin hard and soft keywords), `NameStrategy.java` (Kotlin cases; escape with backticks), `backend/spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java`

## Interfaces

- **Consumes:** `Generator`, `GeneratorContext`, `GeneratorId.KOTLIN_SDK`, `PackageNames.kotlinGroupId()` and `kotlinArtifactId()` (CFG-01), `GeneratorContext.version()`, `TemplateResolver` (GEN-30, same shape as `Templates`), `GeneratedFile`, `FileKind`, `GoldenFiles`, `FixtureSpecs`, `NameStrategy.forLanguage(Language.KOTLIN)`.
- **Produces:**
- `KotlinSdkGenerator implements Generator`, id `KOTLIN_SDK`, files under `{outputDir}sdk/kotlin/`:

  | Path | Kind | Content |
  |---|---|---|
  | `build.gradle.kts` | GENERATED | Kotlin JVM 2.1.0, serialization plugin, `group` = `kotlinGroupId`, `version` = `ctx.version()` |
  | `settings.gradle.kts` | GENERATED | `rootProject.name = "{kotlinArtifactId}"` |
  | `src/main/kotlin/{pkgPath}/{Api}Client.kt` | GENERATED | `class {Api}Client` |
  | `src/main/kotlin/{pkgPath}/ClientConfig.kt` | GENERATED | config DSL |
  | `src/main/kotlin/{pkgPath}/ApiException.kt` | GENERATED | `ApiException` |
  | `src/main/kotlin/{pkgPath}/Transport.kt` | GENERATED | internal `send` |
  | `src/main/kotlin/{pkgPath}/custom/Custom.kt` | CUSTOM_STUB | `internal object CustomExtensions` |
  | `README.md` | GENERATED | GEN-30 README format |

- **Package:** `{kotlinGroupId}.{kotlinArtifactId}`, lowercased, with characters outside `[a-z0-9.]` removed from each segment; `pets-kt` becomes `petskt`. `{pkgPath}` is the package with `.` replaced by `/`. Example: `com.acme` + `pets-kt` → `com.acme.petskt`.
- **Dependencies** (pinned in `build.gradle.kts`): Kotlin JVM `2.1.0`, `kotlin("plugin.serialization")` `2.1.0`, `io.ktor:ktor-client-core`, `ktor-client-cio`, `ktor-client-content-negotiation`, `ktor-serialization-kotlinx-json` at `3.0.3`, `org.jetbrains.kotlinx:kotlinx-serialization-json` `1.7.3`. The toolchain image (GEN-19) must cache these.
- **Client name:** `NameStrategy.forLanguage(Language.KOTLIN).type(info.title)` with `Client` appended once.
- **Client and DSL:**
  ```kotlin
  class PetstoreClient(config: ClientConfig) {
      constructor(block: ClientConfig.() -> Unit) : this(ClientConfig().apply(block))
      // GEN-18 adds one property per tag, e.g. val pets: PetsApi
  }
  class ClientConfig {
      var baseUrl: String = "https://api.example.com"  // default: first server URL
      var httpClient: HttpClient? = null
      var bearerToken: String? = null
      var basicUsername: String? = null
      var basicPassword: String? = null
      val apiKeys: MutableMap<String, String> = mutableMapOf()   // keyed by scheme name
      val headers: MutableMap<String, String> = mutableMapOf()   // sent on every request
  }
  ```
- **Transport** (`internal`, used by GEN-18):
  ```kotlin
  internal suspend inline fun <reified B> PetstoreClient.send(
      method: HttpMethod,
      path: String,
      query: List<Pair<String, String?>>,
      headers: Map<String, String>,
      body: B?,
  ): HttpResponse   // throws ApiException for non-2xx
  ```
  It applies the auth and config headers, omits query pairs whose value is null, serialises `body` with the content-negotiation serializer, and returns the response for the caller to decode with `body<T>()`.
- **`ApiException`:** `class ApiException(val statusCode: Int, val body: String) : RuntimeException("HTTP $statusCode")`.
- **Errors:** a null `kotlinGroupId` or `kotlinArtifactId` throws `IllegalStateException` naming the missing field. No I/O.
- **Naming:** `Language.KOTLIN`: `member` is camelCase, `type` and `file` are PascalCase. Hard and soft keywords are reserved; `escape` wraps them in backticks (for example a property named `value` is emitted as `` `value` ``).

## Tasks

### Task 1: Naming and module registration

- [ ] **Step 1: Write the failing test**

```java
// spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java (add)
@Test void kotlinMembersAreCamelCaseAndTypesPascal() {
  var kt = NameStrategy.forLanguage(KOTLIN);
  assertThat(kt.member("pet_id")).isEqualTo("petId");
  assertThat(kt.type("list-pets")).isEqualTo("ListPets");
  assertThat(kt.file("list-pets")).isEqualTo("ListPets");
}
@Test void kotlinKeywordsAreBackticked() {
  var kt = NameStrategy.forLanguage(KOTLIN);
  assertThat(kt.member("class")).isEqualTo("`class`");
  assertThat(kt.member("value")).isEqualTo("`value`"); // soft keyword
}
@ParameterizedTest
@CsvSource({"KOTLIN, fun, true", "KOTLIN, when, true", "KOTLIN, value, true", "KOTLIN, Fun, false"})
void kotlinReservedWords(Language language, String name, boolean reserved) {
  assertThat(NameStrategy.forLanguage(language).isReserved(name)).isEqualTo(reserved);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :spec-engine:test --tests 'dev.emitkit.spec.naming.NameStrategyTest'`

- [ ] **Step 3: Implement**: add `KOTLIN` to `Language`; add the hard and soft keyword sets to `ReservedWords`; add `case KOTLIN` to `member` (camel), `type` and `file` (Pascal); in `escape`, wrap a reserved name in backticks for Kotlin. Add `generators:kotlin-sdk` to `settings.gradle.kts` and create the module (`build.gradle.kts` as in GEN-13).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :spec-engine:test :generators:kotlin-sdk:compileJava`

- [ ] **Step 5: Commit**: `git commit -m "feat(spec): kotlin naming strategy and kotlin-sdk module"`

### Task 2: Build, client, config DSL, transport and errors

- [ ] **Step 1: Write the failing test**

```java
// generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGeneratorTest.java
private static final String ROOT = ".emitkit/sdk/kotlin/";
private static final String SRC = ROOT + "src/main/kotlin/com/acme/petskt/";

@ParameterizedTest
@ValueSource(strings = {"petstore", "auth-schemes", "polymorphism", "enums", "pagination",
    "no-operation-ids", "reserved-words", "deep-nesting", "multi-tag", "bookshelf"})
void matchesGolden(String fixture) {
  GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
}
@Test void outputIsByteStable() { /* two runs equal */ }
@Test void idIsKOTLIN_SDK() { assertThat(generator.id()).isEqualTo(GeneratorId.KOTLIN_SDK); }
@Test void buildFileCarriesGroupAndVersion() {
  assertThat(content("petstore", ROOT + "build.gradle.kts"))
      .contains("group = \"com.acme\"", "kotlin(\"jvm\") version \"2.1.0\"", "ktor-client-core");
}
@Test void settingsNamesTheArtifact() {
  assertThat(content("petstore", ROOT + "settings.gradle.kts")).contains("rootProject.name = \"pets-kt\"");
}
@Test void packageIsGroupPlusSanitisedArtifact() {
  assertThat(content("petstore", SRC + "PetstoreClient.kt")).startsWith("package com.acme.petskt\n");
}
@Test void configDslSetsBaseUrlAndAuth() {
  assertThat(content("auth-schemes", SRC + "ClientConfig.kt"))
      .contains("var bearerToken: String? = null", "val apiKeys: MutableMap<String, String>");
}
@Test void customStubIsMarked() { /* custom/Custom.kt is CUSTOM_STUB */ }
@Test void missingArtifactIdFailsWithAClearMessage() { /* IllegalStateException naming kotlinArtifactId */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 3: Implement** `KotlinSdkGenerator` and `KotlinClientView` (package, client name, server URL, security schemes, tags) and the templates in the Interfaces. The `send` function calls `HttpClient.request` through the config's `httpClient` (created with `HttpClient(CIO)` when null) and adds the auth and config headers. Golden files: run with `-Dgolden.update=true`, then read every golden file in the diff.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: build, client, errors"`

### Task 3: Worker registration

- [ ] **Step 1: Write the failing test**

```java
// worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorSelectionV2Test.java (add)
@Test void kotlinGeneratorIsRegistered() {
  assertThat(new GeneratorRegistry().get(GeneratorId.KOTLIN_SDK)).isInstanceOf(KotlinSdkGenerator.class);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.GeneratorSelectionV2Test'`

- [ ] **Step 3: Implement**: add `implementation(project(":generators:kotlin-sdk"))` to `worker-app/build.gradle.kts` and `new KotlinSdkGenerator()` to `GeneratorRegistry`'s default list.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): register kotlin sdk generator"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-17`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_KOTLIN` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: the pinned dependency versions, `ClientConfig` fields, the `send` signature and the package rule for GEN-18.
