# GEN-16 · C# SDK: models + resources

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The C# SDK gains `Models/*.cs` (records, wire-typed enums, polymorphic unions) and `Resources/*Api.cs` (async methods per operation with `CancellationToken`), byte-stable and matching goldens across every shared fixture.

**Lane:** GEN · **Depends on:** [GEN-15](GEN-15-csharp-sdk-client.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/gen-16`

**Spec:** v2 §6.1 (C# row) · **Flag:** `SDK_CSHARP` (set by CFG-01; no generator-side check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/{CSharpTypeRenderer,CSharpResourceRenderer}.java`
- Create: `backend/generators/csharp-sdk/src/main/resources/templates/csharp-sdk/{model-record.cs,model-enum.cs,resource.cs}.mustache`
- Modify: `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/CSharpSdkGenerator.java` (emit models and resources), `CSharpClientView.java` (tag properties on the client)
- Modify: `backend/generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/CSharpSdkGeneratorTest.java`; goldens under `src/test/resources/golden/*/.emitkit/sdk/csharp/`

## Interfaces

- **Consumes:** from GEN-15: `CSharpSdkGenerator`, `CSharpClientView`, `PetstoreClient`'s `internal` `SendAsync<TResponse>` and `SendAsync` overloads, `ApiException`, `NameStrategy.forLanguage(Language.CSHARP)`. From `spec-engine`: the `ApiModel` schemas and operations, walked the way `TsTypeRenderer` and `JavaTypeRenderer` walk them.
- **Produces:**
- **`Models/{Name}.cs`** (one file per top-level schema, namespace `{PackageId}.Models`, `using System.Text.Json.Serialization;`):
  - Object → `public sealed record {Name}` with `required` for required, non-nullable properties and `init` accessors:
    ```csharp
    public sealed record Pet {
        [JsonPropertyName("name")] public required string Name { get; init; }
        [JsonPropertyName("tag")] public string? Tag { get; init; }
    }
    ```
    Property name = `NameStrategy.forLanguage(CSHARP).type(prop)` (PascalCase). Types: `string`, `int`, `long` (integer), `double` (number), `bool`, `DateTimeOffset` (date-time), `DateOnly` (date), `List<T>` (arrays), `Dictionary<string, T>` (maps), `JsonNode` (free-form), `?` on optional or nullable.
  - Enum → `public readonly record struct {Name}(string Value)` with `public static readonly {Name} {Member} = new("{wire}");` per value, `ToString()` returning `Value`, and a nested `public sealed class Converter : JsonConverter<{Name}>` that reads and writes the string. The struct is annotated `[JsonConverter(typeof({Name}.Converter))]`.
    - Deviation from the brief, decided here: `JsonStringEnumConverter` on .NET 8 cannot map wire values that are not C# identifiers (`in-progress`), so enums carry their own converter. Report this in the PR.
  - `allOf` → one record with the merged properties.
  - Discriminated `oneOf` → `[JsonPolymorphic(TypeDiscriminatorPropertyName = "{propertyName}")]` and one `[JsonDerivedType(typeof({Variant}), "{value}")]` per variant on an `abstract record {Name}`; each variant `sealed record ... : {Name}` omits the discriminator property (STJ rejects a derived type that repeats it). Value is the mapping key, or the single enum value, or the schema name, in that order.
  - Undiscriminated `oneOf` / `anyOf` → `using JsonNode = System.Text.Json.Nodes.JsonNode;` alias, field typed `JsonNode`.
- **`Resources/{Tag}Api.cs`** (namespace `{PackageId}.Resources`): `public sealed class {Tag}Api` with `internal {Tag}Api({Client} client)`, one method per operation:
  - Signature: `public Task<{Resp}?> {Op}Async({pathParams}, {requiredQuery}, {optional params with default null}, object? body, CancellationToken cancellationToken = default)`. Operations without a JSON response return `Task`.
  - Parameter names: camelCase from `NameStrategy.type(raw)` with the first letter lowered; a C# keyword gets `@` (for example `@class`) using `NameStrategy.forLanguage(CSHARP).isReserved`.
  - Path: interpolated, each path param escaped with `Uri.EscapeDataString`. Query and header params are gathered into `KeyValuePair` arrays and passed to `SendAsync`. Optional query params are omitted when null.
  - Body: a required JSON body is typed (`Pet body`), an optional one is `Pet? body`. An operation with no JSON body takes no body parameter, and the `object? body` in the signature above is dropped.
- **Client change** (in `{Client}.cs`, GEN-15 left a placeholder): one `public {Tag}Api {TagPascal} { get; }` per tag, set in the constructor with `{TagPascal} = new {Tag}Api(this);`, and `using {PackageId}.Resources;`.

## Tasks

### Task 1: Records and enums

- [ ] **Step 1: Write the failing test**

```java
// generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/CSharpSdkGeneratorTest.java (add)
@Test void requiredPropertyIsRequiredAndOptionalIsNullable() {
  assertThat(content("petstore", SRC + "Models/Pet.cs"))
      .contains("public sealed record Pet {")
      .contains("public required string Name { get; init; }")
      .contains("public string? Tag { get; init; }");
}
@Test void enumIsAWireValueStructWithAConverter() {
  assertThat(content("enums", SRC + "Models/StatusEnum.cs"))  // name from the fixture
      .containsPattern("public readonly record struct \\w+\\(string Value\\)")
      .contains("public sealed class Converter : JsonConverter<");
}
@Test void wireValuesThatAreNotIdentifiersSurviveRoundTrip() {
  assertThat(content("enums", SRC + "Models/StatusEnum.cs")).contains("new(\"in-progress\")");
}
@Test void dateTimeMapsToDateTimeOffset() {
  assertThat(content("petstore", SRC + "Models/Pet.cs")).contains("DateTimeOffset");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 3: Implement** `CSharpTypeRenderer` for objects, scalars, arrays, maps, enums and `allOf`, with `model-record.cs.mustache` and `model-enum.cs.mustache`. Golden files: review every changed golden before committing.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: records and enums"`

### Task 2: Polymorphic unions

- [ ] **Step 1: Write the failing test**

```java
@Test void discriminatedUnionUsesJsonPolymorphic() {
  assertThat(content("polymorphism", SRC + "Models/Pet.cs"))
      .contains("[JsonPolymorphic(TypeDiscriminatorPropertyName = \"", "[JsonDerivedType(typeof(Cat)", "public abstract record Pet");
}
@Test void variantOmitsTheDiscriminatorProperty() {
  assertThat(content("polymorphism", SRC + "Models/Cat.cs")).contains("sealed record Cat : Pet")
      .doesNotContainPattern("JsonPropertyName\\(\"kind\"\\)");
}
@Test void undiscriminatedUnionIsJsonNode() {
  assertThat(content("polymorphism", SRC + "Resources/DefaultApi.cs")).contains("Task<JsonNode?> ListShapesAsync(");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 3: Implement** the union branch of `CSharpTypeRenderer`, with the discriminator rule in the Interfaces. Variant properties named as the discriminator are skipped.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: polymorphic unions"`

### Task 3: Resources and client properties

- [ ] **Step 1: Write the failing test**

```java
@Test void operationIsAnAsyncMethodWithCancellation() {
  assertThat(content("petstore", SRC + "Resources/PetsApi.cs"))
      .contains("public Task<Pet?> GetPetAsync(string petId,", "CancellationToken cancellationToken = default)");
}
@Test void pathParamIsEscaped() {
  assertThat(content("petstore", SRC + "Resources/PetsApi.cs")).contains("Uri.EscapeDataString(petId)");
}
@Test void keywordParameterIsAtEscaped() {
  assertThat(content("reserved-words", SRC + "Resources/DefaultApi.cs")).contains("string @class");
}
@Test void clientExposesOnePropertyPerTag() {
  assertThat(content("multi-tag", SRC + "PetstoreClient.cs")).contains("public PetsApi Pets { get; }");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 3: Implement** `CSharpResourceRenderer` and `resource.cs.mustache`, one file per tag (untagged operations go to `DefaultApi`), and the tag properties in `CSharpClientView`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: resources and client properties"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-16`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_CSHARP` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: record and enum shapes (including the enum-converter deviation from `JsonStringEnumConverter`), the `{Tag}Api` method signatures and the client properties that GEN-28 compiles and tests.
