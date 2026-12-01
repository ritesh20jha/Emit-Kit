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
- Modify: `backend/generators/kotlin-sdk/src/main/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGenerator.java` (emit `model/` and `resources/`), `KotlinClientView.java` and `templates/kotlin-sdk/client.kt.mustache` (tag properties on the client), `templates/kotlin-sdk/README.md` (document the four new templates and their variables; `KotlinTemplateReadmeTest` fails otherwise)
- Modify: `backend/generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGeneratorTest.java`; goldens under `src/test/resources/golden/*/.emitkit/sdk/kotlin/`

## Interfaces

- **Consumes:** from GEN-17: `KotlinSdkGenerator`, `KotlinClientView`, `KotlinNames` (`packageOf`, `safeTypeName`), the client class and its `internal val http` / `config`, `ClientConfig`, the `internal` `send` and `decode` functions (`send` takes a `security` list), `sdkJson`, `ApiException`. From `spec-engine`: the `ApiModel` schemas and operations (`ObjectSchema`, `EnumSchema` with its `PrimitiveType`, `OneOfSchema` with `discriminator` and `mapping`, `AllOfSchema`, `RefSchema`, `ArraySchema`, `PrimitiveSchema.format`), walked the way `TsTypeRenderer` and `JavaTypeRenderer` walk them. `NameStrategy.forLanguage(Language.KOTLIN)`.
- **Produces:**
- **`model/{Name}.kt`** (package `{pkg}.model`; explicit imports only, never `.*`; `@file:OptIn(ExperimentalSerializationApi::class)` in a file that uses `@JsonClassDiscriminator`; names pass through `KotlinNames.safeTypeName`):
  - Object → `@Serializable data class {Name}(...)`; an object with no properties is `@Serializable class {Name}` (a data class needs a parameter). Required and non-nullable properties are non-null with no default; optional or nullable ones are `T? = null`. A property has `@SerialName("{wire}")` when its Kotlin name, backticks removed, differs from the wire name. Property name = `NameStrategy.member(prop)` (camelCase, backticked when a keyword).
  - Types: `String` (string, date-time, date, every other format), `Int` (int32), `Long` (int64 and unformatted integer), `Double` (number), `Boolean`, `List<T>` (array), `Map<String, T>` (map), `JsonElement` (free-form or unknown; `kotlinx.serialization.json.JsonElement`). Date-time is a `String` in v2 so the SDK needs no datetime dependency.
  - String enum → `@Serializable enum class {Name} { @SerialName("{wire}") {Member}, ... }`, member = `NameStrategy.type(value)`.
  - **Integer and number enums have no generated enum class**: the schema is `typealias {Name} = Long` (or `Double`) in `model/{Name}.kt`, because `@SerialName` would put the number on the wire as a string.
  - `allOf` → one data class with the merged properties.
  - **Discriminated `oneOf`** (has `discriminator`, every option a `RefSchema` to an object schema) → `@Serializable @JsonClassDiscriminator("{propertyName}") sealed interface {Name}`, and each option's data class gets `@SerialName("{value}")` and `: {Name}`. The value is the `mapping` key, else the single enum value of the discriminator property, else the schema name. An option omits the discriminator property (kotlinx rejects a property that repeats the discriminator). The renderer collects each union's options first, so an option's file knows its interface; an option listed by two unions implements both. kotlinx reads the discriminator wherever it sits in the JSON object.
  - Undiscriminated `oneOf` / `anyOf`, or a union with an inline option → `typealias {Name} = JsonElement` in `model/{Name}.kt`.
- **`resources/{Tag}Api.kt`** (package `{pkg}.resources`, imports `{pkg}.model.{Used}` one by one): `class {Tag}Api internal constructor(private val client: {Client})`, one suspend function per operation, sorted by operation id. An untagged operation has tag `default` (`Operation.tag()`), so `DefaultApi` holds them.
  - Signature: `suspend fun {op}({pathParams}, {requiredQueryAndHeader}, body: {BodyType}, {optional params, each = null}): {Resp}`. A required body is positional and non-null; an optional body is `body: {BodyType}? = null` first among the optional ones. No JSON body → no `body` parameter. No 2xx response schema → no return type (`Unit`). The response type is the first 2xx response that has a schema.
  - Parameter names are `NameStrategy.member(raw)` (backticked keywords).
  - Path: a string template; each path value is `encodeURLPathPart(value.toString())` (`io.ktor.http.encodeURLPathPart`). Query pairs are `List<Pair<String, String?>>` with `value?.toString()`; a null optional value is omitted by `send`. Header params go in the headers map; cookie params as a `Cookie` header.
  - Calls `client.send(HttpMethod.{Method}, path, query, headers, {securityLiteral}, body)` and returns `.decode()`, or nothing when there is no response schema. `{securityLiteral}` is built in `KotlinResourceRenderer` (`listOf(listOf("bearerAuth"))`).
- **Client change** (`client.kt.mustache`): one `val {tag}: {Tag}Api = {Tag}Api(this)` per tag (`member(tag)`), with an explicit `import {pkg}.resources.{Tag}Api` each.

## Tasks

### Task 1: Data classes and enums

- [ ] **Step 1: Write the failing test**

```java
// generators/kotlin-sdk/src/test/java/dev/emitkit/gen/kotlinsdk/KotlinSdkGeneratorTest.java (add)
@Test void requiredPropertyIsNonNullAndOptionalIsNullable() {
  assertThat(content("petstore", SRC + "model/Pet.kt"))
      .contains("@Serializable", "data class Pet(", "val name: String,", "val tag: String? = null");
}
@Test void enumConstantsCarrySerialNames() {                // bookshelf Genre has "non-fiction"
  assertThat(content("bookshelf", SRC + "model/Genre.kt"))
      .contains("@Serializable", "enum class Genre", "@SerialName(\"non-fiction\")", "NonFiction");
}
@Test void integerEnumIsAPrimitiveAlias() {
  assertThat(content("enums", SRC + "model/Priority.kt")).contains("typealias Priority = Long");
}
@Test void wireNameThatDiffersGetsSerialName() {            // no fixture has a snake_case property, so hand-build one
  // ApiModel with schema Thing { pet_id: string (required) } → `@SerialName("pet_id") val petId: String,`
}
@Test void wireNameThatMatchesHasNoSerialName() {
  assertThat(content("petstore", SRC + "model/Pet.kt")).doesNotContain("@SerialName");
}
@Test void schemaNamedLikeAKotlinTypeIsRenamed() {          // reserved-words has schemas Object, String, None, Error
  assertThat(relativePaths("reserved-words")).contains("model/StringModel.kt");
}
@Test void keywordPropertyIsBackticked() { /* hand-built ApiModel: property "class" → `val `class`: String` and no @SerialName */ }
@Test void emptyObjectIsAPlainClass() { /* hand-built ApiModel: ObjectSchema with no properties → "@Serializable class Empty" */ }
@Test void dateTimeIsString() {
  assertThat(content("bookshelf", SRC + "model/Book.kt")).doesNotContain("kotlinx.datetime");
}
@Test void filesImportExplicitlyAndNeverWithAWildcard() {
  assertThat(allKotlin("bookshelf")).doesNotContainPattern("(?m)^import .*\\.\\*$");
}
// helpers relativePaths(fixture) (generated paths under SRC) and allKotlin(fixture) (all .kt content), like JavaSdkGeneratorTest's
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 3: Implement** `KotlinTypeRenderer` for objects, enums, scalars, lists, maps and `allOf`, with `model.kt.mustache` and `model-enum.kt.mustache`. Resolve a `RefSchema` to a numeric enum through its alias. Write files through `KotlinSdkGenerator`. Golden files: review each changed golden before committing.

- [ ] **Step 4: Run it — expect PASS** (`-Dgolden.update=true` once, then `git diff` the golden dir)

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: data classes and enums"`

### Task 2: Sealed unions

- [ ] **Step 1: Write the failing test**

```java
@Test void discriminatedUnionIsASealedInterfaceWithClassDiscriminator() {
  assertThat(content("polymorphism", SRC + "model/Pet.kt"))
      .contains("@JsonClassDiscriminator(\"petType\")", "sealed interface Pet", "@file:OptIn(ExperimentalSerializationApi::class)");
}
@Test void variantIsSerialNamedImplementsTheInterfaceAndOmitsTheDiscriminator() {
  String cat = content("polymorphism", SRC + "model/Cat.kt");
  assertThat(cat).contains("@SerialName(\"cat\")", "data class Cat(", ") : Pet").doesNotContain("petType");
}
@Test void undiscriminatedUnionIsAJsonElementAlias() {
  assertThat(content("polymorphism", SRC + "model/Shape.kt")).contains("typealias Shape = JsonElement");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 3: Implement** the union branch, with `model-union.kt.mustache` for the sealed interface. Collect each union's options before rendering, so every option's data class gets its `@SerialName` and `: {Name}` supertypes and drops the discriminator property.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: sealed unions"`

### Task 3: Resources and client properties

- [ ] **Step 1: Write the failing test**

```java
@Test void operationIsASuspendFunction() {
  assertThat(content("petstore", SRC + "resources/PetsApi.kt"))
      .contains("suspend fun getPetById(petId: Long): Pet",
          "suspend fun listPets(limit: Int? = null): List<Pet>");
}
@Test void requiredBodyIsPositionalAndNoResponseHasNoReturnType() {
  assertThat(content("petstore", SRC + "resources/PetsApi.kt")).contains("suspend fun createPet(body: Pet) {");
}
@Test void pathParamIsPathEncoded() {
  assertThat(content("petstore", SRC + "resources/PetsApi.kt")).contains("encodeURLPathPart(petId.toString())");
}
@Test void securityRequirementsAreSentWithEachCall() {
  assertThat(content("auth-schemes", SRC + "resources/DefaultApi.kt")).contains("listOf(listOf(");
}
@Test void clientExposesOnePropertyPerFirstTag() {
  assertThat(content("multi-tag", SRC + "MultiTagClient.kt"))
      .contains("val pets: PetsApi = PetsApi(this)", "val store: StoreApi = StoreApi(this)",
          "import com.acme.petskt.resources.PetsApi");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 3: Implement** `KotlinResourceRenderer` and `resource.kt.mustache`, one file per tag (untagged operations go to `DefaultApi`), plus the tag properties and their imports in `KotlinClientView`. Then check the output of `petstore`, `polymorphism`, `enums`, `reserved-words` and `bookshelf`: `ktlint --format "**/*.kt"` must exit 0 and `kotlinc` (jars from GEN-19's vendor directory on the classpath, serialization plugin on) must compile it, in a temp copy of `sdk/kotlin/`. GEN-20 repeats this for every fixture in the toolchain image.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:kotlin-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): kotlin sdk: resources and client properties"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-18`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_KOTLIN` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: the model shapes (date-time as `String`, numeric enums as aliases), the `{Tag}Api` suspend signatures and the client properties that GEN-28 compiles and tests.
