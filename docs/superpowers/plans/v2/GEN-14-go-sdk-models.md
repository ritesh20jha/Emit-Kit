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
- Modify: `backend/generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoSdkGeneratorTest.java`; goldens under `src/test/resources/golden/*/.emitkit/sdk/go/`

## Interfaces

- **Consumes:** from GEN-13: `GoSdkGenerator`, `GoClientView`, `NameStrategy.forLanguage(Language.GO)`, the `Client` struct, `do(ctx, method, path, query, header, body, out)`, `APIError`. From `spec-engine`: the `ApiModel` schemas, operations, parameters and request/response bodies, walked the same way `TsTypeRenderer` and `JavaTypeRenderer` walk them (inline objects get a name from their path, as in v1).
- **Produces:**
- **`models.go`** (one file, package as GEN-13):
  - Object schema → `type {Name} struct`. Each property: `{GoField} {GoType} \`json:"{wire}"\``. Required and non-nullable → value type with `json:"{wire}"`. Optional or nullable → pointer with `json:"{wire},omitempty"`. Field name = `NameStrategy.member(prop)`, type-cased.
  - Go types: `string`; `date-time` and `date` strings → `time.Time` (adds `"time"` import); `integer` → `int64`; `number` → `float64`; `boolean` → `bool`; array → `[]T`; map (additionalProperties) → `map[string]T`; free-form object or unknown → `json.RawMessage`.
  - Enum → `type {Name} string` and a `const (...)` block: `{Name}{Member} {Name} = "{wire}"`, member = `NameStrategy.type(value)`.
  - `allOf` → one struct with the merged properties.
  - Discriminated `oneOf` (has `discriminator`) → `type {Name} interface { is{Name}() }`; each variant struct gets `func (*{Variant}) is{Name}() {}`; a decoder `func Decode{Name}(data []byte) ({Name}, error)` reads `propertyName` and unmarshals into the variant named by the mapping (or the schema name, as the Java generator's fallback rules).
  - Undiscriminated `oneOf` / `anyOf` → `type {Name} = json.RawMessage`.
- **`{tag}_service.go`** (one per tag; untagged operations go to `default_service.go`):
  - `type {Tag}Service struct { client *Client }`; `Client` gets one exported field per tag, `{TagPascal} *{Tag}Service`, set in `New{Client}`.
  - Method per operation: `func (s *{Tag}Service) {Op}(ctx context.Context, {pathParams}, {requiredQueryAndHeaderParams}, body {BodyType}, opts *{Op}Options) ({Resp}, error)`.
    - Path params are positional, in path order. Required query and header params are positional after them. Required body is positional; optional body is `body *{BodyType}`.
    - Optional query, header and cookie params go in `type {Op}Options struct` with pointer fields, named `{Op}Options`; `opts` may be nil.
    - Operations with no 2xx JSON body return `error` only; otherwise `({ResponseType}, error)`.
    - Path is built with `url.PathEscape(fmt.Sprint(v))` for each path param.
- Reserved names: a model or method name equal to a Go keyword gets `_`; `Object` and `Error` are not reserved in Go and keep their names.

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
@Test void enumsAreTypedStringConstants() {
  assertThat(content("enums", ROOT + "models.go"))
      .containsPattern("type \\w+ string")
      .containsPattern("const \\(\\n\\t\\w+\\s+\\w+ = \"");
}
@Test void dateTimeFieldsUseTimeTime() {
  assertThat(content("petstore", ROOT + "models.go")).contains("time.Time").contains("\"time\"");
}
@Test void goldensMatchForEveryFixture() { /* the matchesGolden parameterized test from GEN-13 now covers models.go */ }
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
@Test void discriminatedUnionIsAnInterfaceWithADecoder() {
  assertThat(content("polymorphism", ROOT + "models.go"))
      .contains("type Pet interface {", "isPet()", "func DecodePet(data []byte) (Pet, error) {");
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

- [ ] **Step 3: Implement** the union branch of `GoTypeRenderer`: the interface, the marker method on each variant, and `DecodeX` with a `switch` on the discriminator string. An unmapped discriminator value returns `fmt.Errorf("unknown {Name} type %q", v)`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): go sdk: discriminated unions"`

### Task 3: Services and operations

- [ ] **Step 1: Write the failing test**

```java
@Test void eachTagGetsAServiceFile() {
  assertThat(relativePaths("multi-tag")).contains("pets_service.go");   // tag "pets"
}
@Test void operationTakesPathParamsThenBodyThenOptions() {
  assertThat(content("petstore", ROOT + "pets_service.go"))
      .contains("func (s *PetsService) GetPet(ctx context.Context, petId string, opts *GetPetOptions) (Pet, error) {");
}
@Test void operationWithoutJsonResponseReturnsErrorOnly() {
  assertThat(content("petstore", ROOT + "pets_service.go"))
      .containsPattern("func \\(s \\*\\w+Service\\) DeletePet\\(ctx context.Context, petId string[^)]*\\) error \\{");
}
@Test void pathParamIsEscaped() {
  assertThat(content("petstore", ROOT + "pets_service.go")).contains("url.PathEscape(fmt.Sprint(petId))");
}
@Test void keywordOperationIdIsSafe() {
  // reserved-words: operationId "class" → method Class (exported, cannot clash with the keyword)
  assertThat(content("reserved-words", ROOT + "default_service.go")).contains(") Class(");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 3: Implement** `GoServiceRenderer` and `service.go.mustache`: one file per tag, the `{Op}Options` struct only when the operation has optional parameters, the method body calls `s.client.do(ctx, "{METHOD}", path, query, header, body, &out)` with `query` built from `url.Values` and `header` from `http.Header`. Add the `{TagPascal}` fields to `Client` in `client.go` through `GoClientView`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): go sdk: services and operations"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-14`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_GO` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: the `models.go` type rules, the `{Tag}Service` and `{Op}Options` shapes, and the `Decode{Name}` function names that GEN-28 compiles and tests.
