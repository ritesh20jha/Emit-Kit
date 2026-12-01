# GEN-17 · Kotlin SDK: build, client, errors

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `KotlinSdkGenerator` (`KOTLIN_SDK`) emits the Gradle build, the Ktor-based client with a config DSL, `ApiException`, the shared `send` transport and the user-owned `custom/` stub, byte-stable and matching goldens; it is registered in the worker like the v1 generators.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-17`

**Spec:** v2 §6.1 (Kotlin row) · **Flag:** `SDK_KOTLIN` (enforced by CFG-01; the generator has no flag check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create (module): `backend/generators/kotlin-sdk/build.gradle.kts`, `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/{KotlinSdkGenerator,KotlinClientView,KotlinNames,package-info}.java`
- Create (templates): `backend/generators/kotlin-sdk/src/main/resources/templates/kotlin-sdk/{build.gradle.kts,settings.gradle.kts,editorconfig,client.kt,client-config.kt,api-exception.kt,transport.kt,custom.kt,README.md}.mustache` (`README.md.mustache` is the generated SDK's README)
- Create (template docs, not rendered, GEN-30 format): `backend/generators/kotlin-sdk/src/main/resources/templates/kotlin-sdk/README.md`
- Create (test): `backend/generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/{KotlinSdkGeneratorTest,KotlinTemplateReadmeTest}.java`; goldens under `src/test/resources/golden/{fixture}/`; `backend/worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorRegistryKotlinTest.java`
- Modify: `backend/settings.gradle.kts` (add `"generators:kotlin-sdk"`), `backend/worker-app/build.gradle.kts` (add the dependency), `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (add `new KotlinSdkGenerator()`; GEN-13 and GEN-15 edit the same list, so whichever merges later keeps the others)
- Modify (additive only): `backend/spec-engine/src/main/java/dev/emitkit/spec/naming/Language.java` (add `KOTLIN`), `ReservedWords.java` (Kotlin keywords and the `case KOTLIN` of `of`), `NameStrategy.java` (`KOTLIN` in the `member` and `file` switches; backticks in `escape`), `backend/spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java`. Adding an enum value breaks every exhaustive `switch (language)`, so all three switches are edited in this PR and the v1 cases stay byte-identical.

## Interfaces

- **Consumes:** `Generator` (GEN-30 default `templateName()` → `"kotlin-sdk"`, `templateContractVersion()` → 1; no override), `GeneratorContext` (with `templateOverrides()`), `GeneratorId.KOTLIN_SDK`, `PackageNames.kotlinGroupId()` and `kotlinArtifactId()` (CFG-01), `Templates.forGenerator("kotlin-sdk", ctx.templateOverrides())` (GEN-30, built per `generate` call), `TemplateReadme` (GEN-30 testFixtures), `GeneratedFile`, `FileKind`, `GoldenFiles`, `FixtureSpecs`, `Operation.securityRequirements()`, `SecurityScheme`, `NameStrategy.forLanguage(Language.KOTLIN)`.
- **Produces:**
- `KotlinSdkGenerator implements Generator` (`dev.emitkit.gen.kotlinsdk`), id `KOTLIN_SDK`, files under `{outputDir}sdk/kotlin/` (its own `sdkRoot(outputDir)`, the same normalisation as `JavaSdkGenerator`'s):

  | Path | Kind | Content |
  |---|---|---|
  | `build.gradle.kts` | GENERATED | Kotlin JVM 2.1.0, serialization plugin, `group` = `kotlinGroupId`, `version` = `ctx.version()` |
  | `settings.gradle.kts` | GENERATED | `rootProject.name = "{kotlinArtifactId}"` |
  | `.editorconfig` | GENERATED | `root = true`; for `*.{kt,kts}`: `ktlint_code_style = ktlint_official`, `max_line_length = off`, and `ktlint_standard_filename`, `_property-naming`, `_enum-entry-name-case`, `_class-naming` = `disabled` (the toolchain's `ktlint --format` autocorrects style but fails on these four, which spec-derived names can break) |
  | `src/main/kotlin/{pkgPath}/{Client}.kt` | GENERATED | `class {Client}` |
  | `src/main/kotlin/{pkgPath}/ClientConfig.kt` | GENERATED | config DSL |
  | `src/main/kotlin/{pkgPath}/ApiException.kt` | GENERATED | `ApiException` |
  | `src/main/kotlin/{pkgPath}/Transport.kt` | GENERATED | internal `send`, `decode` and `sdkJson` |
  | `src/main/kotlin/{pkgPath}/custom/CustomExtensions.kt` | CUSTOM_STUB | `internal object CustomExtensions` (the file is named after its one class) |
  | `README.md` | GENERATED | dependency snippet and a client example |

- **Package:** `{kotlinGroupId}.{kotlinArtifactId}`, then per `.`-separated segment: lower-cased, every character outside `[a-z0-9]` removed, an empty result becomes `sdk`, a leading digit gets `_` prefixed, a Kotlin hard keyword gets `_` appended. `pets-kt` → `petskt`; `com.acme` + `pets-kt` → `com.acme.petskt`. `{pkgPath}` is the package with `.` replaced by `/`. `build.gradle.kts` keeps `group` verbatim.
- **Dependencies** (pinned in `build.gradle.kts`, the versions GEN-19 vendors): Kotlin JVM `2.1.0`, `kotlin("plugin.serialization")` `2.1.0`, `io.ktor:ktor-client-core`, `ktor-client-cio` at `3.0.3`, `org.jetbrains.kotlinx:kotlinx-serialization-json` `1.7.3`. The SDK does its own JSON, so it does not need the content-negotiation plugin; GEN-19 vendors it anyway.
- **Client name:** `NameStrategy.forLanguage(Language.KOTLIN).type(info.title)` with `Client` appended once.
- **Client and DSL:**
  ```kotlin
  class PetstoreClient(config: ClientConfig) {
      constructor(block: ClientConfig.() -> Unit) : this(ClientConfig().apply(block))
      internal val config: ClientConfig = config
      internal val http: HttpClient = config.httpClient ?: HttpClient(CIO)   // a supplied client is used as is, with no plugins assumed
      // GEN-18 adds one property per tag, e.g. val pets: PetsApi = PetsApi(this)
  }
  class ClientConfig {
      var baseUrl: String = "https://api.bookshelf.example.com/v1"  // first absolute http(s) server URL without '{'; otherwise ""
      var httpClient: HttpClient? = null
      var bearerToken: String? = null         // every bearer, oauth2 and openIdConnect scheme
      var basicUsername: String? = null
      var basicPassword: String? = null
      val apiKeys: MutableMap<String, String> = mutableMapOf()   // keyed by scheme name
      val headers: MutableMap<String, String> = mutableMapOf()   // sent on every request
  }
  ```
- **Transport** (`internal`, used by GEN-18). `internal inline` code may only touch `internal` or public members, hence the `internal` fields above:
  ```kotlin
  internal val sdkJson = Json { ignoreUnknownKeys = true; explicitNulls = false }   // file has @file:OptIn(ExperimentalSerializationApi::class)

  internal suspend inline fun <reified B> PetstoreClient.send(
      method: HttpMethod,
      path: String,                         // already expanded and escaped by GEN-18
      query: List<Pair<String, String?>>,
      headers: Map<String, String>,
      security: List<List<String>>,         // Operation.securityRequirements(), as a literal
      body: B?,
  ): HttpResponse                           // throws ApiException for non-2xx

  internal suspend inline fun <reified T> HttpResponse.decode(): T   // sdkJson.decodeFromString(bodyAsText())
  ```
  `send` fails with `IllegalStateException("baseUrl is required")` when `config.baseUrl` is blank, and sends nothing. The URL is `config.baseUrl.trimEnd('/') + path` with the non-null query pairs encoded by Ktor's `parameters`. A non-null `body` is encoded with `sdkJson.encodeToString` and sent as `application/json`, which does not depend on plugins of a user-supplied `HttpClient`. `Accept: application/json`; `config.headers`, then the call's `headers`. **Security** (the Go SDK's rule): the first alternative in `security` whose schemes all have a credential is applied and nothing else; an empty alternative is satisfied at once and sends nothing; none satisfied sends no credential. Credentials: bearer, oauth2, openIdConnect → `Authorization: Bearer {bearerToken}`; basic → `Authorization: Basic ...` when both username and password are set; apiKey → `apiKeys[schemeName]` in the header, query or `Cookie` header the scheme's `in` names. A non-2xx response throws `ApiException(status, bodyAsText())`.
- **`ApiException`:** `open class ApiException(val statusCode: Int, val body: String) : RuntimeException("HTTP $statusCode")`.
- **Errors:** a null or blank `kotlinGroupId` or `kotlinArtifactId` throws `IllegalStateException("kotlinGroupId is required for kotlin")` (or `kotlinArtifactId`). No I/O.
- **Imports:** every generated `.kt` file lists explicit imports for exactly what it uses, sorted. The toolchain's `ktlint` cannot autocorrect wildcard imports, so `import x.*` never appears.
- **Naming** (additive; the TypeScript, Python and Java results do not change): `Language.KOTLIN` `member` is camelCase, `type` and `file` are PascalCase. The hard and soft keywords are reserved; `escape` wraps a reserved name in backticks (`class` → `` `class` ``, `value` → `` `value` ``). A leading digit still gets `_`.
- **Type-name clashes** (`KotlinNames.safeTypeName(name, taken)`, used by GEN-18): a schema, resource or enum name that equals one the generated code or the default imports use (`String`, `Int`, `Long`, `Double`, `Boolean`, `Any`, `Unit`, `Nothing`, `List`, `Map`, `Set`, `Pair`, `Array`, `Error`, `Exception`, `Throwable`, `JsonElement`, `Serializable`, `SerialName`, `HttpClient`, `HttpMethod`, `HttpResponse`, `ApiException`, `ClientConfig`, the client name, or an already taken name) gets `Model` appended, repeated until free. A same-package `String` would otherwise shadow `kotlin.String` in every model file. `taken` is filled in schema-map order, so the result is stable.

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
@Test void existingLanguagesAreUnchangedByKotlin() {
  assertThat(NameStrategy.forLanguage(JAVA).member("pet_id")).isEqualTo("petId");
  assertThat(NameStrategy.forLanguage(TYPESCRIPT).file("HTTPServer")).isEqualTo("http-server");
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
      .contains("group = \"com.acme\"", "version = \"1.0.0\"", "kotlin(\"jvm\") version \"2.1.0\"", "ktor-client-core:3.0.3");
}
@Test void editorconfigDisablesTheRulesKtlintCannotAutocorrect() {
  assertThat(content("petstore", ROOT + ".editorconfig")).contains("max_line_length = off", "ktlint_standard_filename = disabled");
}
@Test void packageSegmentsAreSanitised() {
  assertThat(KotlinNames.packageOf("com.acme", "pets-kt")).isEqualTo("com.acme.petskt");
  assertThat(KotlinNames.packageOf("com.fun", "2pets")).isEqualTo("com.fun_._2pets");
  assertThat(KotlinNames.packageOf("com.acme", "---")).isEqualTo("com.acme.sdk");
}
@Test void noWildcardImportsAnywhere() {
  assertThat(generator.generate(FixtureSpecs.load("petstore"), ctx()))
      .filteredOn(f -> f.path().endsWith(".kt"))
      .allSatisfy(f -> assertThat(f.content()).doesNotContainPattern("(?m)^import .*\\.\\*$"));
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
  assertThat(content("bookshelf", SRC + "ClientConfig.kt")).contains("var baseUrl: String = \"https://api.bookshelf.example.com/v1\"");
}
@Test void sendTakesTheSecurityRequirementsAndRequiresABaseUrl() {
  assertThat(content("petstore", SRC + "Transport.kt")).contains("security: List<List<String>>", "baseUrl is required", "trimEnd('/')");
}
@Test void customStubIsMarked() { /* custom/CustomExtensions.kt has kind CUSTOM_STUB */ }
@Test void missingArtifactIdFailsWithAClearMessage() { /* IllegalStateException, message "kotlinArtifactId is required for kotlin" */ }
@Test void typeNameClashGetsModelSuffix() {
  assertThat(KotlinNames.safeTypeName("String", Set.of())).isEqualTo("StringModel");
}
// ctx(): new GeneratorContext(".emitkit/", "1.0.0", new PackageNames(null, "pets", null, null, null, null, null, "com.acme", "pets-kt"), List.of("kotlin"), Optional.empty())
// KotlinTemplateReadmeTest: the same three checks as GoTemplateReadmeTest (GEN-13) for "kotlin-sdk".
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 3: Implement** `KotlinSdkGenerator` and `KotlinClientView` (package, client name, server URL, security schemes, tags) and the templates in the Interfaces. `send` calls `http.request` (the client's `internal val http`) and adds the auth and config headers. Kotlin object and string literals in the view, not the template, wherever they contain `{{`. Golden files: run with `-Dgolden.update=true`, then read every golden file in the diff. Check the output before committing, for `petstore`, `auth-schemes` and `reserved-words`: copy `sdk/kotlin/` to a temp dir and run `ktlint --format "**/*.kt"` (exit 0), then `kotlinc` with the jars GEN-19 vendors on the classpath (or, once GEN-19 is merged, the toolchain image). GEN-20 repeats it for every fixture.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: build, client, errors"`

### Task 3: Worker registration

- [ ] **Step 1: Write the failing test**

```java
// worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorRegistryKotlinTest.java (new)
@Test void kotlinGeneratorIsRegistered() {
  assertThat(new GeneratorRegistry().require(GeneratorId.KOTLIN_SDK)).isInstanceOf(KotlinSdkGenerator.class);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.GeneratorRegistryKotlinTest'`

- [ ] **Step 3: Implement**: add `implementation(project(":generators:kotlin-sdk"))` to `worker-app/build.gradle.kts` and `new KotlinSdkGenerator()` to `GeneratorRegistry`'s default list.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.GeneratorRegistryKotlinTest' :worker-app:compileJava`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): register kotlin sdk generator"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-17`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_KOTLIN` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: the pinned dependency versions, `ClientConfig` fields, the `send` / `decode` signatures (including `security`), `KotlinNames.packageOf` / `safeTypeName` and the package rule for GEN-18. Note that `SyntaxCheckStep.languagesOf` for `sdk/kotlin/` is GEN-19's, not this ticket's.
