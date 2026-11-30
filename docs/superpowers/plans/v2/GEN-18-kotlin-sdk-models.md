# GEN-18 · Kotlin SDK: models + resources

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The Kotlin SDK gains `model/` (`@Serializable` data classes, enums, sealed unions) and `resources/` (suspend functions per operation), byte-stable and matching goldens across every shared fixture.

**Lane:** GEN · **Depends on:** [GEN-17](GEN-17-kotlin-sdk-client.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/gen-18`

**Spec:** v2 §6.1 (Kotlin row) · **Flag:** `SDK_KOTLIN` (set by CFG-01; no generator-side check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/{KotlinTypeRenderer,KotlinResourceRenderer}.java`
- Create: `backend/generators/kotlin-sdk/src/main/resources/templates/kotlin-sdk/{model.kt,model-enum.kt,model-union.kt,resource.kt}.mustache`
- Modify: `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGenerator.java` (emit `model/` and `resources/`), `KotlinClientView.java` (tag properties on the client)
- Modify: `backend/generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGeneratorTest.java`; goldens under `src/test/resources/golden/*/.emitkit/sdk/kotlin/`

## Interfaces

- **Consumes:** from GEN-17: `KotlinSdkGenerator`, `KotlinClientView`, the `PetstoreClient` class, `ClientConfig`, the `send` inline function and `ApiException`. From `spec-engine`: the `ApiModel` schemas and operations, walked the way `TsTypeRenderer` and `JavaTypeRenderer` walk them. `NameStrategy.forLanguage(Language.KOTLIN)`.
- **Produces:**
- **`model/{Name}.kt`** (package `{pkg}.model`, `@file:OptIn(ExperimentalSerializationApi::class)` where a union is present):
  - Object → `@Serializable data class {Name}(...)`. Required and non-nullable properties are non-null with no default; optional or nullable ones are `T? = null`. Each property has `@SerialName("{wire}")` when the Kotlin name differs from the wire name. Property name = `NameStrategy.member(prop)` (camelCase, backticked when a keyword).
  - Types: `String` (string, date-time, date), `Long` (integer), `Double` (number), `Boolean`, `List<T>` (array), `Map<String, T>` (map), `JsonElement` (free-form). Date-time is a `String` in v2 so the SDK needs no datetime dependency.
  - Enum → `@Serializable enum class {Name} { @SerialName("{wire}") {Member}, ... }`, member = `NameStrategy.type(value)`.
  - `allOf` → one data class with the merged properties.
  - Discriminated `oneOf` → `@Serializable @JsonClassDiscriminator("{propertyName}") sealed interface {Name}` with one `@Serializable @SerialName("{value}") data class {Variant}(...) : {Name}` per variant. The value is the mapping key, else the single enum value, else the schema name. A variant omits the discriminator property (kotlinx rejects a repeated one).
  - Undiscriminated `oneOf` / `anyOf` → `typealias {Name} = JsonElement`.
- **`resources/{Tag}Api.kt`** (package `{pkg}.resources`): `class {Tag}Api internal constructor(private val client: {Client})`, one suspend function per operation:
  - Signature: `suspend fun {op}({pathParams}, {requiredQueryAndHeader}, body: {BodyType}?, {optionalParams with = null}): {Resp}`. Operations with no JSON body return `Unit`.
  - Path: built with `encodeURLPathPart` from `io.ktor.http` for each path parameter. Query pairs go in `List<Pair<String, String?>>`; a null optional value is passed as `null` and omitted by `send`.
  - Calls `client.send(HttpMethod.{Method}, path, query, headers, body)` and returns `response.body<{Resp}>()`, or `Unit` when there is no body.
- **Client change** (in `{Client}.kt`): one `val {tag}: {Tag}Api = {Tag}Api(this)` per tag (`member(tag)` name), with `import {pkg}.resources.*`.

## Tasks

### Task 1: Data classes and enums

- [ ] **Step 1: Write the failing test**

```java
// generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGeneratorTest.java (add)
@Test void requiredPropertyIsNonNullAndOptionalIsNullable() {
  assertThat(content("petstore", SRC + "model/Pet.kt"))
      .contains("@Serializable", "data class Pet(", "val name: String,", "val tag: String? = null");
}
@Test void enumConstantsCarrySerialNames() {
  assertThat(content("enums", SRC + "model/StatusEnum.kt"))  // name from the fixture
      .contains("@Serializable", "enum class ", "@SerialName(\"in-progress\")");
}
@Test void wireNameThatDiffersGetsSerialName() {
  assertThat(content("petstore", SRC + "model/Pet.kt")).contains("@SerialName(\"");
}
@Test void keywordPropertyIsBackticked() {
  assertThat(content("reserved-words", SRC + "model/Object_.kt")).contains("`class`");
}
@Test void dateTimeIsString() {
  assertThat(content("petstore", SRC + "model/Pet.kt")).doesNotContain("kotlinx.datetime");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 3: Implement** `KotlinTypeRenderer` for objects, enums, scalars, lists, maps and `allOf`, with `model.kt.mustache` and `model-enum.kt.mustache`. Write files through `KotlinSdkGenerator`. Golden files: review each changed golden before committing.

- [ ] **Step 4: Run it — expect PASS** (`-Dgolden.update=true` once, then `git diff` the golden dir)

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: data classes and enums"`

### Task 2: Sealed unions

- [ ] **Step 1: Write the failing test**

```java
@Test void discriminatedUnionIsASealedInterfaceWithClassDiscriminator() {
  assertThat(content("polymorphism", SRC + "model/Pet.kt"))
      .contains("@JsonClassDiscriminator(\"", "sealed interface Pet");
}
@Test void variantIsSerialNamedAndImplementsTheInterface() {
  assertThat(content("polymorphism", SRC + "model/Cat.kt"))
      .contains("@SerialName(\"cat\")", "data class Cat(", ") : Pet");
}
@Test void undiscriminatedUnionIsAJsonElementAlias() {
  assertThat(content("polymorphism", SRC + "model/Shapes.kt")).contains("typealias").contains("JsonElement");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 3: Implement** the union branch, with `model-union.kt.mustache` for the sealed interface and the variant rule from the Interfaces.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: sealed unions"`

### Task 3: Resources and client properties

- [ ] **Step 1: Write the failing test**

```java
@Test void operationIsASuspendFunction() {
  assertThat(content("petstore", SRC + "resources/PetsApi.kt"))
      .contains("suspend fun getPet(petId: String", "): Pet");
}
@Test void pathParamIsPathEncoded() {
  assertThat(content("petstore", SRC + "resources/PetsApi.kt")).contains("encodeURLPathPart(petId)");
}
@Test void noBodyOperationReturnsUnit() {
  assertThat(content("petstore", SRC + "resources/PetsApi.kt"))
      .containsPattern("suspend fun deletePet\\([^)]*\\): Unit");
}
@Test void clientExposesOnePropertyPerTag() {
  assertThat(content("multi-tag", SRC + "PetstoreClient.kt")).contains("val pets: PetsApi = PetsApi(this)");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 3: Implement** `KotlinResourceRenderer` and `resource.kt.mustache`, one file per tag (untagged operations go to `DefaultApi`), plus the tag properties in `KotlinClientView`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: resources and client properties"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-18`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_KOTLIN` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: the model shapes (date-time as `String`), the `{Tag}Api` suspend signatures and the client properties that GEN-28 compiles and tests.
