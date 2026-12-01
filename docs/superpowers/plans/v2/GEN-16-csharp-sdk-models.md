# GEN-16 · C# SDK: models + resources

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The C# SDK gains `Models/*.cs` (records, wire-typed enums, polymorphic unions) and `Resources/*Api.cs` (async methods per operation with `CancellationToken`), byte-stable and matching goldens across every shared fixture.

**Lane:** GEN · **Depends on:** [GEN-15](GEN-15-csharp-sdk-client.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/gen-16`

**Spec:** v2 §6.1 (C# row) · **Flag:** `SDK_CSHARP` (set by CFG-01; no generator-side check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/{CSharpTypeRenderer,CSharpResourceRenderer}.java`
- Create: `backend/generators/csharp-sdk/src/main/resources/templates/csharp-sdk/{model-record.cs,model-enum.cs,model-union.cs,resource.cs}.mustache`
- Modify: `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/CSharpSdkGenerator.java` (emit models and resources), `CSharpClientView.java` and `templates/csharp-sdk/client.cs.mustache` (tag properties on the client), `templates/csharp-sdk/README.md` (document the four new templates and their variables; `CSharpTemplateReadmeTest` fails otherwise)
- Modify: `backend/generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/CSharpSdkGeneratorTest.java`; goldens under `src/test/resources/golden/*/.emitkit/sdk/csharp/`

## Interfaces

- **Consumes:** from GEN-15: `CSharpSdkGenerator`, `CSharpClientView`, `CSharpNames` (`namespaceOf`, `safeTypeName`), the client's `internal` `SendAsync<TResponse>` / `SendAsync` (with the `security` argument), `Transport.Json` and `Transport.Format`, `ApiException`, `NameStrategy.forLanguage(Language.CSHARP)`. From `spec-engine`: the `ApiModel` schemas and operations (`ObjectSchema`, `EnumSchema` with its `PrimitiveType`, `OneOfSchema` with `discriminator` and `mapping`, `AllOfSchema`, `RefSchema`, `ArraySchema`, `PrimitiveSchema.format`), walked the way `TsTypeRenderer` and `JavaTypeRenderer` walk them (inline objects get a name from their path).
- **Produces:**
- **`Models/{Name}.cs`** (one file per top-level schema, `namespace {Namespace}.Models;`, `using System.Text.Json.Serialization;`; type names pass through `CSharpNames.safeTypeName`):
  - Object → `public sealed record {Name}` with `required` for required, non-nullable properties and `init` accessors:
    ```csharp
    public sealed record Pet {
        [JsonPropertyName("name")] public required string Name { get; init; }
        [JsonPropertyName("tag")] public string? Tag { get; init; }
    }
    ```
    Property name = `NameStrategy.forLanguage(CSHARP).member(prop)`; a name equal to the record's own name or to `EqualityContract` gets `_` appended (C# forbids a member named like its type). Types: `string`, `int` (int32), `long` (int64 and unformatted integer), `double` (number), `bool`, `DateTimeOffset` (date-time), `DateOnly` (date), `List<T>` (arrays), `Dictionary<string, T>` (maps), `JsonNode` (free-form object or unknown; `using System.Text.Json.Nodes;`), `?` on optional or nullable. An object with no properties is `public sealed record {Name};`.
  - String enum → `public readonly record struct {Name}(string Value)` with `public static readonly {Name} {Member} = new("{wire}");` per value (member = `NameStrategy.type(value)`; a member named `{Name}`, `Value`, `Converter`, `ToString`, `Equals`, `GetHashCode` or `Deconstruct` gets `_` appended), `ToString()` returning `Value`, and a nested `public sealed class Converter : JsonConverter<{Name}>` that reads and writes the JSON string. The struct carries `[JsonConverter(typeof({Name}.Converter))]`. Deviation from the brief (`JsonStringEnumConverter`), decided here: on .NET 8 that converter cannot map wire values that are not C# identifiers (`in-progress`). Report it in the PR.
  - **Integer and number enums have no generated type**: a property, parameter or response of such an enum is `long` / `double` (a numeric enum sent as the string `"1"` would be rejected by the API). The schema gets no file.
  - `allOf` → one record with the merged properties.
  - **Discriminated `oneOf`** (has `discriminator`, every option a `RefSchema` to an object schema) → `[JsonConverter(typeof({Name}Converter))] public abstract record {Name}`, each variant `public sealed record {Variant} : {Name}` keeping its own discriminator property as an ordinary property. `.NET 8`'s `[JsonPolymorphic]` only reads a discriminator that is the first JSON property, and API servers do not promise that, so the base type carries a hand-written converter in the same file: `Read` copies the value into a `JsonDocument`, reads the discriminator property by name, picks the variant (by `mapping`, else by the option's schema name) and calls `JsonSerializer.Deserialize(root, variantType, options)`; an unknown or missing value throws `JsonException($"unknown {Name} type '{value}'")`. `Write` calls `JsonSerializer.Serialize(writer, value, value.GetType(), options)`. The attribute is on the base record only; `JsonConverterAttribute` on a type is not applied to its derived types, so the variants serialise normally. GEN-28's C# tests round-trip one variant with the discriminator last.
  - Undiscriminated `oneOf` / `anyOf`, or a union with an inline option → typed `JsonNode` wherever it is used; no file.
- **`Resources/{Tag}Api.cs`** (`namespace {Namespace}.Resources;`, `using {Namespace}.Models;`): `public sealed class {Tag}Api` with `internal {Tag}Api({Client} client)`, one method per operation, sorted by operation id. An untagged operation has tag `default` (`Operation.tag()`), so `DefaultApi` holds them.
  - Signature, in this order (C# requires every optional parameter after the required ones): `public Task<{Resp}?> {Op}Async({pathParams}, {requiredQueryAndHeader}, {BodyType} body, {optional params, each with = null}, CancellationToken cancellationToken = default)`. A required body is `{BodyType} body` in the required block; an optional body is `{BodyType}? body = null` first among the optional ones. No JSON body → no `body` parameter. No 2xx response schema → `Task` with no type argument. The response type is the first 2xx response that has a schema.
  - Parameter names: `member(raw)` with the first letter lower-cased; `isReserved` on that → `@` prefix (`in` → `@in`).
  - Path: an interpolated string; each path value goes through `Uri.EscapeDataString(Transport.Format(value))` (a `string` parameter needs no `Format`). Query and header values are `Transport.Format(value)`; a null optional value is omitted. Header params go in the headers argument; cookie params as a `Cookie: name=value` header.
  - Calls `client.SendAsync<{Resp}>(HttpMethod.{Method}, path, query, headers, {securityLiteral}, body, cancellationToken)`. `{securityLiteral}` is built in `CSharpResourceRenderer` (`new[] { new[] { "bearerAuth" } }`), never in the template text, because `{{` is a Mustache tag.
- **Client change** (`client.cs.mustache`, which GEN-15 left a marker for): one `public {Tag}Api {TagPascal} { get; }` per tag, set in the constructor with `{TagPascal} = new {Tag}Api(this);`, and `using {Namespace}.Resources;`. A tag whose Pascal name equals the client's own name gets `Api` appended (a member cannot be named like its type).

## Tasks

### Task 1: Records and enums

- [ ] **Step 1: Write the failing test**

```java
// generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/CSharpSdkGeneratorTest.java (add)
// ROOT as in GEN-15's test; helpers relativePaths(fixture) (generated paths under ROOT) and allModels(fixture) (all Models/*.cs concatenated), written like JavaSdkGeneratorTest's.
@Test void requiredPropertyIsRequiredAndOptionalIsNullable() {
  assertThat(content("petstore", ROOT + "Models/Pet.cs"))
      .contains("public sealed record Pet {")
      .contains("public required string Name { get; init; }")
      .contains("public string? Tag { get; init; }");
}
@Test void stringEnumIsAWireValueStructWithAConverter() {
  assertThat(content("enums", ROOT + "Models/Color.cs"))
      .contains("public readonly record struct Color(string Value)", "public static readonly Color Red = new(\"red\");",
          "public sealed class Converter : JsonConverter<Color>");
}
@Test void wireValuesThatAreNotIdentifiersSurvive() {            // bookshelf Genre has "non-fiction"
  assertThat(content("bookshelf", ROOT + "Models/Genre.cs")).contains("NonFiction = new(\"non-fiction\")");
}
@Test void integerEnumHasNoTypeAndIsALong() {
  assertThat(relativePaths("enums")).doesNotContain("Models/Priority.cs");
  assertThat(content("enums", ROOT + "Models/Item.cs")).contains("long? Priority");
}
@Test void dateTimeMapsToDateTimeOffsetAndDateToDateOnly() {      // bookshelf has both
  assertThat(content("bookshelf", ROOT + "Models/Author.cs")).contains("DateOnly? Born");
  assertThat(allModels("bookshelf")).contains("DateTimeOffset");
}
@Test void schemaNamedLikeABclTypeIsRenamed() {
  assertThat(relativePaths("reserved-words")).contains("Models/ObjectModel.cs", "Models/StringModel.cs");
}
@Test void propertyNamedLikeItsRecordGetsASuffix() { /* hand-built ApiModel: schema "Pet" with property "pet" → `Pet_` */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 3: Implement** `CSharpTypeRenderer` for objects, scalars, arrays, maps, enums and `allOf`, with `model-record.cs.mustache` and `model-enum.cs.mustache`. Resolve a `RefSchema` to a numeric enum to `long` / `double`. Golden files: review every changed golden before committing.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: records and enums"`

### Task 2: Polymorphic unions

- [ ] **Step 1: Write the failing test**

```java
@Test void discriminatedUnionHasAnOrderIndependentConverter() {
  assertThat(content("polymorphism", ROOT + "Models/Pet.cs"))
      .contains("[JsonConverter(typeof(PetConverter))]", "public abstract record Pet", "class PetConverter : JsonConverter<Pet>",
          "JsonDocument", "\"petType\"", "case \"cat\":", "unknown Pet type")
      .doesNotContain("JsonPolymorphic");
}
@Test void variantIsASealedRecordOfTheBase() {
  assertThat(content("polymorphism", ROOT + "Models/Cat.cs")).contains("sealed record Cat : Pet");
}
@Test void undiscriminatedUnionIsJsonNode() {
  assertThat(content("polymorphism", ROOT + "Resources/DefaultApi.cs")).contains("Task<JsonNode?> ListShapesAsync(");
  assertThat(relativePaths("polymorphism")).doesNotContain("Models/Shape.cs");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 3: Implement** the union branch of `CSharpTypeRenderer` and `model-union.cs.mustache`: the abstract base, its converter class, and a `: {Name}` base list on every variant record. The renderer first collects, for each discriminated union, the schemas it lists, so a variant knows its base.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: polymorphic unions"`

### Task 3: Resources and client properties

- [ ] **Step 1: Write the failing test**

```java
@Test void operationIsAnAsyncMethodWithCancellation() {
  assertThat(content("petstore", ROOT + "Resources/PetsApi.cs"))
      .contains("public Task<Pet?> GetPetByIdAsync(long petId, CancellationToken cancellationToken = default)");
}
@Test void optionalParametersFollowRequiredOnes() {
  assertThat(content("petstore", ROOT + "Resources/PetsApi.cs"))
      .contains("public Task<List<Pet>?> ListPetsAsync(int? limit = null, CancellationToken cancellationToken = default)",
          "public Task CreatePetAsync(Pet body, CancellationToken cancellationToken = default)");
}
@Test void pathParamIsFormattedAndEscaped() {
  assertThat(content("petstore", ROOT + "Resources/PetsApi.cs")).contains("Uri.EscapeDataString(Transport.Format(petId))");
}
@Test void keywordParameterIsAtEscaped() {                        // reserved-words: path /items/{in}
  assertThat(content("reserved-words", ROOT + "Resources/DefaultApi.cs")).contains("string @in");
}
@Test void clientExposesOnePropertyPerFirstTag() {
  assertThat(content("multi-tag", ROOT + "MultiTagClient.cs")).contains("public PetsApi Pets { get; }", "public StoreApi Store { get; }");
}
@Test void securityRequirementsAreSentWithEachCall() {
  assertThat(content("auth-schemes", ROOT + "Resources/DefaultApi.cs")).contains("new[] { new[] {");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 3: Implement** `CSharpResourceRenderer` and `resource.cs.mustache`, one file per tag (untagged operations go to `DefaultApi`), and the tag properties in `CSharpClientView`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`
  Then compile the output of `petstore`, `polymorphism`, `enums`, `reserved-words` and `bookshelf` with a local .NET 8 SDK (`dotnet build -nologo` in a temp copy of `sdk/csharp/`); it must build with no errors. GEN-20 repeats it for every fixture in the toolchain image.

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: resources and client properties"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-16`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_CSHARP` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: record and enum shapes (including the enum-converter deviation from `JsonStringEnumConverter`, numeric enums as `long` / `double`, and the order-independent union converter), the `{Tag}Api` method signatures and the client properties that GEN-28 compiles and tests.
