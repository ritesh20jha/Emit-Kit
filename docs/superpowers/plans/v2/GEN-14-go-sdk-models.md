# GEN-14 · Go SDK: models + services

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The Go SDK gains `models.go` (structs, typed enums, discriminated unions) and one `{tag}_service.go` per tag with a method per operation, all byte-stable and matching goldens across every shared fixture, including `reserved-words`.

**Lane:** GEN · **Depends on:** [GEN-13](GEN-13-go-sdk-client.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/gen-14`

**Spec:** v2 §6.1 (Go row) · **Flag:** `SDK_GO` (set by CFG-01; no generator-side check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/go-sdk/src/main/java/dev/emitkit/gen/gosdk/GoTypeRenderer.java`, `GoServiceRenderer.java`
- Create: `backend/generators/go-sdk/src/main/resources/templates/go-sdk/{models.go,service.go}.mustache`
- Modify: `backend/generators/go-sdk/src/main/java/dev/emitkit/gen/gosdk/GoSdkGenerator.java` (append `models.go` and the service files), `GoClientView.java` (tag list with service field names)
- Modify: `backend/generators/go-sdk/src/main/resources/templates/go-sdk/client.go.mustache` (the resource fields and their wiring in `New{Client}`), `templates/go-sdk/README.md` (document the two new templates and their variables; `GoTemplateReadmeTest` fails otherwise)
- Modify: `backend/generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoSdkGeneratorTest.java`; goldens under `src/test/resources/golden/*/.emitkit/sdk/go/`

## Interfaces

- **Consumes:** from GEN-13: `GoSdkGenerator`, `GoClientView`, `GoTemplateReadmeTest`, `NameStrategy.forLanguage(Language.GO)` (`type`/`member` PascalCase and exported, `file` snake_case, `isReserved` for the 25 keywords), the `{Client}` struct, `request` and `(*{Client}).do(ctx, request, out)`, `APIError`, the package-name rule. From `spec-engine`: `ApiModel` schemas, `Operation` (`tag`, `parameters`, `requestBody`, `responses`, `securityRequirements`), `Schema` subtypes (`ObjectSchema`, `EnumSchema` with its `PrimitiveType`, `OneOfSchema` with `discriminator` and `mapping`, `AllOfSchema`, `RefSchema`, `ArraySchema`, `PrimitiveSchema.format`), walked the same way `TsTypeRenderer` and `JavaTypeRenderer` walk them (inline objects get a name from their path, as in v1).
- **Produces:**
- **`models.go`** (one file, package as GEN-13; imports `encoding/json`, `fmt` and `time` only when the rendered file uses them, since an unused import does not compile):
  - Object schema → `type {Name} struct`. Each property: `{GoField} {GoType} \`json:"{wire}"\``. Required and non-nullable → value type with `json:"{wire}"`. Optional or nullable → pointer with `json:"{wire},omitempty"`; the exception is a type that is already nilable (`[]T`, `map[string]T`, `json.RawMessage`), which stays a value with `omitempty`. Field name = `NameStrategy.member(prop)`.
  - Go types: `string`; `date-time` → `time.Time`; `date` and every other string format (uuid, binary, ...) → `string` (`time.Time` cannot decode `2026-01-02`); `integer` → `int64`; `number` → `float64`; `boolean` → `bool`; array → `[]T`; map (additionalProperties) → `map[string]T`; free-form object or unknown → `json.RawMessage`; `RefSchema` → the referenced type name.
  - Enum → `type {Name} string` for string enums (`int64` / `float64` for integer / number enums) and a `const (...)` block: `{Name}{Member} {Name} = {literal}`, member = `NameStrategy.type(value)` (`"1"` → `X1`), literal quoted for strings and bare for numbers.
  - `allOf` → one struct with the merged properties of every part (a `RefSchema` part is resolved to its object).
  - **Discriminated `oneOf`** (has `discriminator`, every option a `RefSchema` to an object schema) → a wrapper struct, so it decodes in any position (field, slice, map value, response) without custom code in the structs that hold it:
    ```go
    type Pet struct {
        Cat *Cat   // one pointer field per option, named by the option's Go type
        Dog *Dog
    }
    func (v *Pet) UnmarshalJSON(data []byte) error  // reads the discriminator property, sets exactly one field
    func (v Pet) MarshalJSON() ([]byte, error)      // marshals the one non-nil field; an error when none or several are set
    ```
    The discriminator value selects the option by `mapping` (value → schema name), else by the option's own schema name, the Java generator's fallback. An unknown or missing value returns `fmt.Errorf("unknown {Name} type %q", value)`. Any other `oneOf` / `anyOf` (no discriminator, or an inline option) → `type {Name} = json.RawMessage`.
  - **Name clashes:** one `taken` set is seeded with GEN-13's names (`Option`, `RequestEditor`, `APIError`, the client type) and filled as names are chosen. A model, `{Tag}Service` or `{Op}Options` whose name is taken gets the suffix `Model`, `Service` or `Options` appended once more (`Option` → `OptionModel`), and the same rule is applied again until it is free. Output order is the order of the model's schema map, so the result is stable.
- **`{tag}_service.go`** (file name `NameStrategy.file(tag) + "_service.go"`; an untagged operation belongs to the tag `default`, so it shares `default_service.go` with a tag that is literally named `default`):
  - `type {Tag}Service struct { client *{Client} }`; the client struct gets one exported field per tag, `{TagPascal} *{Tag}Service`, set in `New{Client}` before the options run.
  - Method per operation, sorted by operation id: `func (s *{Tag}Service) {Op}(ctx context.Context, {pathParams}, {requiredQueryAndHeaderParams}, body {BodyType}, opts *{Op}Options) ({Resp}, error)`.
    - Parameter names are the lower-camel form of `member(name)` (first letter lower-cased). A name that is a Go keyword (`isReserved` on the lower-camel form) or one of the names the method body uses (`ctx`, `body`, `opts`, `s`, `err`, `out`, `r`, `resp`, `request`, `q`, `h`, `c`, and the imported packages `context`, `fmt`, `url`, `http`, `json`, `time`) gets `_` appended (`type` → `type_`, `url` → `url_`).
    - Path params are positional, in path order. Required query and header params follow. A required body is positional; an optional body is `body *{BodyType}`.
    - Optional query, header and cookie params go in `type {Op}Options struct` (exported pointer fields, same value-type exception as models); `opts` may be nil, and the type is not generated when the operation has no optional parameters (the method then has no `opts` argument).
    - Operations with no 2xx response schema return `error` only; otherwise `({ResponseType}, error)` using the first 2xx response that has a schema. Date and date-time parameters are `string`.
    - The request is `request{method: "GET", path: "/pets/" + url.PathEscape(fmt.Sprint(petId)), query: q, header: h, cookies: c, security: {securityLiteral}, body: body}`; `q` is `url.Values` filled with `q.Set(wire, fmt.Sprint(v))` (`q.Add` per element for arrays). `securityLiteral` is built in `GoServiceRenderer` (`[][]string{{"bearerAuth"}}`), never in the template, because `{{` is a Mustache tag. Imports (`context` always; `fmt`, `net/url`, `net/http`, `encoding/json`) are chosen per file from what its methods use. `header` replaces the client-wide value of each key it sets (GEN-13 `do` precedence: defaults, then `WithHeader` values, then `r.header`); it does not append to them.
- Go keywords are never a type or method name because those are PascalCase; the keyword rule above covers parameters, the only lower-case identifiers.

## Tasks

### Task 1: Structs, enums and scalar types

- [ ] **Step 1: Write the failing test**

```java
// generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoSdkGeneratorTest.java (add)
@Test void requiredPropertyIsAValueAndOptionalIsAPointer() {
  assertThat(content("petstore", ROOT + "models.go"))
      .contains("type Pet struct {")
      .containsPattern("\\n\\tName\\s+string\\s+`json:\"name\"`")
      .containsPattern("\\n\\tTag\\s+\\*string\\s+`json:\"tag,omitempty\"`");
}
@Test void stringEnumsAreTypedStringConstants() {
  assertThat(content("enums", ROOT + "models.go"))
      .contains("type Color string")
      .containsPattern("ColorRed\\s+Color = \"red\"");
}
@Test void integerEnumsAreTypedInt64Constants() {
  assertThat(content("enums", ROOT + "models.go"))
      .contains("type Priority int64")
      .containsPattern("PriorityX1\\s+Priority = 1");
}
@Test void dateTimeIsTimeTimeAndDateIsAString() {            // bookshelf has both formats
  String models = content("bookshelf", ROOT + "models.go");
  assertThat(models).contains("time.Time").contains("\t\"time\"\n");
  assertThat(models).containsPattern("\\n\\tBorn\\s+\\*?string\\s+`json:\"born");   // Author.born is `format: date`
}
@Test void schemaNamedOptionIsRenamed() { /* hand-built ApiModel with a schema "Option" and "APIError": OptionModel, APIErrorModel */ }
@Test void unusedImportsAreNeverEmitted() {
  assertThat(content("enums", ROOT + "models.go")).doesNotContain("\"time\"", "\"fmt\"", "\"encoding/json\"");
}
// the matchesGolden parameterized test from GEN-13 now covers models.go and the services for every fixture
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 3: Implement** `GoTypeRenderer` for the object, scalar, array, map, enum and `allOf` cases; `models.go.mustache` for the package header and import block (`encoding/json`, `time` only when used). Write `models.go` through `GoSdkGenerator.generate`.

- [ ] **Step 4: Run it — expect PASS** (review every changed golden before accepting: `-Dgolden.update=true`, then `git diff` the golden dir)

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): go sdk: structs and enums"`

### Task 2: Discriminated and undiscriminated unions

- [ ] **Step 1: Write the failing test**

```java
@Test void discriminatedUnionIsAWrapperWithJsonMethods() {
  assertThat(content("polymorphism", ROOT + "models.go"))
      .contains("type Pet struct {", "\tCat *Cat", "func (v *Pet) UnmarshalJSON(data []byte) error {", "func (v Pet) MarshalJSON() ([]byte, error) {");
}
@Test void unknownDiscriminatorValueIsAnError() {
  assertThat(content("polymorphism", ROOT + "models.go")).contains("fmt.Errorf(\"unknown Pet type %q\"");
}
@Test void undiscriminatedUnionIsRawJson() {
  assertThat(content("polymorphism", ROOT + "models.go")).contains("json.RawMessage");
}
@Test void discriminatorSubtypeNamesFollowTheMapping() {
  // bookshelf: mapping value "print" selects PrintFormat, "ebook" selects EbookFormat
  assertThat(content("bookshelf", ROOT + "models.go"))
      .contains("case \"print\":", "case \"ebook\":", "case \"audio\":");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 3: Implement** the union branch of `GoTypeRenderer`: the wrapper struct and its two methods. `UnmarshalJSON` first unmarshals into `struct{ D string \`json:"{discriminator}"\` }`, then `switch`es on it and unmarshals `data` into the matching option. Emit the methods as plain Java strings built in the renderer (no `{{`). `models.go.mustache` takes the finished body.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): go sdk: discriminated unions"`

### Task 3: Services and operations

- [ ] **Step 1: Write the failing test**

```java
@Test void eachFirstTagGetsAServiceFile() {          // multi-tag: the operation's tag is its first tag
  assertThat(relativePaths("multi-tag")).contains("pets_service.go", "store_service.go", "admin_service.go");
}
@Test void untaggedOperationsShareDefaultService() {
  assertThat(relativePaths("enums")).contains("default_service.go");
}
@Test void pathParamIsPositionalAndEscaped() {
  assertThat(content("petstore", ROOT + "pets_service.go"))
      .contains("func (s *PetsService) GetPetById(ctx context.Context, petId int64) (Pet, error) {",
                "url.PathEscape(fmt.Sprint(petId))");
}
@Test void optionalQueryParamGoesInOptions() {
  assertThat(content("petstore", ROOT + "pets_service.go"))
      .contains("func (s *PetsService) ListPets(ctx context.Context, opts *ListPetsOptions) ([]Pet, error) {",
                "type ListPetsOptions struct {");
}
@Test void operationWithoutResponseSchemaReturnsErrorOnly() {     // createPet answers 201 with no body
  assertThat(content("petstore", ROOT + "pets_service.go"))
      .contains("func (s *PetsService) CreatePet(ctx context.Context, body Pet) error {");
}
@Test void keywordOperationIdIsSafe() {
  // reserved-words: operationIds class, delete, import, default → methods Class, Delete, Import, Default
  assertThat(content("reserved-words", ROOT + "default_service.go")).contains(") Class(", ") Import(", ") Default(");
}
@Test void keywordAndPackageNamedParametersAreSuffixed() {
  // hand-built ApiModel with operation parameters named "type", "url" and "ctx" → `type_`, `url_`, `ctx_`
  // (reserved-words has `{in}`, which is not a Go keyword and stays `in`)
}
@Test void importsFollowTheMethodsOfTheFile() {
  // a hand-built service whose only operation has no path or query params imports neither "fmt" nor "net/url"
}
@Test void clientHasOneFieldPerTag() {
  assertThat(content("multi-tag", ROOT + "client.go")).contains("Pets *PetsService", "Store *StoreService", "Admin *AdminService");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 3: Implement** `GoServiceRenderer` and `service.go.mustache`: one file per tag, the `{Op}Options` struct only when the operation has optional parameters, the method body calls `s.client.do(ctx, request{method: "{METHOD}", path: path, query: query, header: header, cookies: c, security: {securityLiteral}, body: body}, &out)` (GEN-13's `do` signature) with `query` built from `url.Values` and `header` from `http.Header`. Add the `{TagPascal}` fields to `Client` in `client.go` through `GoClientView`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): go sdk: services and operations"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-14`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_GO` and on when the flag is on.
- [ ] The generated Go for `petstore`, `polymorphism`, `reserved-words` and `bookshelf` passes `gofmt -l .` (prints nothing) and `go vet ./...` with a local Go 1.23 (`GOFLAGS=-mod=readonly GOPROXY=off`); GEN-20 repeats it for every fixture in the toolchain image.
- [ ] PR description lists what this ticket **Produces**: the `models.go` type rules (wrapper structs for discriminated unions, `json.RawMessage` for the rest), the `{Tag}Service` and `{Op}Options` shapes and the name-clash rule, which GEN-28 compiles and tests.
