# GEN-21 · Deterministic example synthesizer

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A pure `ExampleSynthesizer` in `generators/core` gives one example JSON value per request body and response, taken from the spec when it has one and built from the schema with fixed rules otherwise, with the same output for the same spec.

**Lane:** GEN · **Depends on:** — · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/gen-21`

**Spec:** v2 §6.2 (Postman example bodies, mock values) · **Flag:** none (core library; no user-visible output until GEN-22 and GEN-23 ship behind their flags)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `backend/spec-engine/src/main/java/dev/emitkit/spec/model/RequestBody.java`, `Parameter.java`, `Response.java` (add `example`)
- Modify: `backend/spec-engine/src/main/java/dev/emitkit/spec/parse/OperationMapper.java` (fill `example` from the media type)
- Create: `backend/generators/core/src/main/java/dev/emitkit/gen/core/ExampleSynthesizer.java`
- Create: `backend/generators/core/src/main/java/dev/emitkit/gen/core/JsonSchemaRenderer.java` (moved from `backend/generators/mcp/src/main/java/dev/emitkit/gen/mcp/JsonSchemaRenderer.java`, now public)
- Modify: `backend/generators/core/build.gradle.kts` (add `implementation(libs.jackson.databind)`)
- Modify: `backend/generators/mcp/src/main/java/dev/emitkit/gen/mcp/` (import the core `JsonSchemaRenderer`; delete the local copy)
- Test: `backend/generators/core/src/test/java/dev/emitkit/gen/core/ExampleSynthesizerTest.java`, `backend/spec-engine/src/test/java/dev/emitkit/spec/parse/ExampleCaptureTest.java`

## Interfaces

- **Consumes:** `ApiModel`, `Operation`, `RequestBody`, `Response`, `Parameter`, `Schema` and its variants (spec-engine); `PrimitiveType` (`STRING`, `INTEGER`, `NUMBER`, `BOOLEAN`).
- **Produces:**

**spec-engine model (`dev.emitkit.spec.model`)**
- `RequestBody(boolean required, String contentType, Schema schema, @Nullable Object example)`. The old 3-argument constructor stays and passes `null`.
- `Response(String status, @Nullable String description, @Nullable Schema schema, @Nullable Object example)`. The old 3-argument constructor stays.
- `Parameter(String name, ParamLocation in, boolean required, Schema schema, @Nullable String description, @Nullable Object example)`. The old 5-argument constructor stays.
- `example` holds the media type's `example`, or the `value` of the first entry of `examples`, as a plain Java value (`Map`, `List`, `String`, `Number`, `Boolean`). `null` when the spec gives none.

**generators/core (`dev.emitkit.gen.core`)**
- `public final class ExampleSynthesizer`
  - `public ExampleSynthesizer(Map<String, Schema> schemas)`
  - `public Optional<Object> requestExample(Operation op)`: the request body's `example` when not null, else `synthesize(body.schema())`. Empty when the op has no request body.
  - `public Optional<Object> responseExample(Operation op, String status)`: the response's `example` when not null, else `synthesize(schema)`. Empty when the status is absent or the response has no schema.
  - `public Object synthesize(Schema schema)`: schema-only path. Never null for a non-null schema, except an `EnumSchema` with no values (returns `null`).
  - `public static String toJson(Object value)`: Jackson pretty printer, two-space indent, LF line endings, one trailing newline, property order preserved.
- `public final class JsonSchemaRenderer` (moved, no behaviour change)
  - `public JsonSchemaRenderer(Map<String, Schema> schemas)`
  - `public Map<String, Object> render(Schema schema, @Nullable String description)`

**Fixed sample values** (`synthesize`):

| Schema | Value |
|---|---|
| string, no format | `"string"` |
| string, `date-time` | `"2026-01-01T00:00:00Z"` |
| string, `date` | `"2026-01-01"` |
| string, `uuid` | `"00000000-0000-4000-8000-000000000000"` |
| string, `email` | `"user@example.com"` |
| string, `uri` or `url` | `"https://example.com/"` |
| string, any other format | `"string"` |
| integer | `1` (Integer) |
| number | `1.0` (Double) |
| boolean | `true` |
| enum | first value, parsed as its primitive type (`STRING` keeps text; `INTEGER` becomes `Integer` or `Long`; `NUMBER` becomes `Double`; `BOOLEAN` parses) |
| object | every property, in model order, each synthesized |
| array | one item: `List.of(synthesize(items))` |
| oneOf | the first option |
| allOf | the maps of all parts, merged in part order, later keys overwrite |
| ref | the target schema, expanded at most 3 refs deep on the current path. A ref beyond the third returns an empty map `{}` |

Nullable schemas yield the same sample as non-nullable ones.

## Tasks

### Task 1: Spec examples into the model

- [ ] **Step 1: Write the failing test**

`backend/spec-engine/src/test/java/dev/emitkit/spec/parse/ExampleCaptureTest.java`. Use the existing parser entry point in the test package. Use the spec helper already used by `OperationMapper` tests.

```java
@Test void requestBodyExample_takenFromMediaTypeExample() {
  // components: petstore fixture with requestBody content application/json: { example: {name: "Rex"} }
  var op = operation("createPet");
  assertThat(op.requestBody().example()).isEqualTo(Map.of("name", "Rex"));
}
@Test void requestBodyExample_takenFromFirstExamplesValue() {
  // examples: { a: { value: {name: "Fido"} }, b: { value: {name: "Max"} } }
  assertThat(op.requestBody().example()).isEqualTo(Map.of("name", "Fido"));
}
@Test void noExample_isNull() { assertThat(op.requestBody().example()).isNull(); }
@Test void responseAndParameterExamples_captured() { /* 200 response example and a query param example */ }
@Test void oldThreeArgRequestBody_stillCompiles() {
  assertThat(new RequestBody(true, "application/json", new PrimitiveSchema(PrimitiveType.STRING, null, false, null)).example()).isNull();
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :spec-engine:test --tests 'dev.emitkit.spec.parse.ExampleCaptureTest'`
Expected: compile error, `example()` does not exist.

- [ ] **Step 3: Implement**

1. Add `@Nullable Object example` as the last component of `RequestBody`, `Response` and `Parameter`. Add the old arity as a secondary constructor that calls the canonical one with `null`. Keep `Objects.requireNonNull` checks in the canonical constructor as they are.
2. In `OperationMapper`, where it builds `new RequestBody(...)` (around line 220) and `new Parameter(...)` (around line 176), pass the example from the swagger `MediaType`. Use `mediaType.getExample()` first. If null and `getExamples()` is non-empty, take the first entry's `getValue().getValue()`. Use the same helper for parameters (their `Content`/`example` fields). For responses, do the same on the `ApiResponse` content.
3. Convert swagger example values to plain Java values with `Json.mapper().convertValue(node, Object.class)` or the spec-engine's existing mapper. Do not keep swagger objects in the model.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :spec-engine:test`
Expected: all spec-engine tests pass, including the existing ones. The three constructors are binary-compatible for existing callers.

- [ ] **Step 5: Commit**: `git commit -m "feat(spec): capture request, response and parameter examples"`

### Task 2: Move the JSON Schema renderer to core

- [ ] **Step 1: Write the failing test**

`backend/generators/core/src/test/java/dev/emitkit/gen/core/JsonSchemaRendererTest.java`:

```java
@Test void movedRenderer_keepsModelOrderAndRefInlining() {
  var model = FixtureSpecs.load("petstore");
  var pet = new JsonSchemaRenderer(model.schemas()).render(model.schemas().get("Pet"), null);
  assertThat(pet).containsKey("properties");
  assertThat(pet).doesNotContainKey("$ref");
}
```

The mcp goldens are the regression proof for the move. They must not change in this task. Do not add a new core golden for the renderer.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.JsonSchemaRendererTest'`
Expected: compile error, `JsonSchemaRenderer` is not in core.

- [ ] **Step 3: Implement**

1. `git mv` the mcp `JsonSchemaRenderer.java` to `generators/core/src/main/java/dev/emitkit/gen/core/`. Change its package to `dev.emitkit.gen.core`. Make the class and its `JsonSchemaRenderer(Map<String, Schema>)` constructor and `render(Schema, String)` method `public`. Keep the `Pattern` constants private.
2. Update the mcp generator to import `dev.emitkit.gen.core.JsonSchemaRenderer`. Its `Json` writer stays in mcp.
3. Core's `build.gradle.kts` gains `implementation(libs.jackson.databind)` (used by `ExampleSynthesizer.toJson`).

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:core:test :generators:mcp:test`
Expected: PASS. The mcp goldens are unchanged. The golden diff is empty.

- [ ] **Step 5: Commit**: `git commit -m "refactor(core): move JsonSchemaRenderer from mcp to core"`

### Task 3: ExampleSynthesizer

- [ ] **Step 1: Write the failing test**

`backend/generators/core/src/test/java/dev/emitkit/gen/core/ExampleSynthesizerTest.java`:

```java
@Test void specExampleWins_overSynthesis() {
  var op = opWithBody(new RequestBody(true, "application/json", objectSchema(), Map.of("name", "Rex")));
  assertThat(new ExampleSynthesizer(Map.of()).requestExample(op)).contains(Map.of("name", "Rex"));
}
@Test void stringFormats_useFixedValues() {
  assertThat(synth("date-time")).isEqualTo("2026-01-01T00:00:00Z");
  assertThat(synth("date")).isEqualTo("2026-01-01");
  assertThat(synth("uuid")).isEqualTo("00000000-0000-4000-8000-000000000000");
  assertThat(synth("email")).isEqualTo("user@example.com");
  assertThat(synth("uri")).isEqualTo("https://example.com/");
  assertThat(synth("hostname")).isEqualTo("string");
}
@Test void enum_takesFirstValue() { /* enum [a,b] -> "a"; integer enum [7,8] -> 7 */ }
@Test void arrayHasOneItem() { /* array of integer -> List.of(1) */ }
@Test void numberIsDouble_integerIsOne_booleanIsTrue() { /* 1.0, 1, true */ }
@Test void objectKeepsModelOrder() { /* {"b":...,"a":...} stays b then a */ }
@Test void refDepthCutAtThree() { /* A -> B -> A -> B: the fourth ref is {} */ }
@Test void sameSpec_sameJsonBytes() {
  var model = FixtureSpecs.load("petstore");
  var s = new ExampleSynthesizer(model.schemas());
  var op = model.operations().getFirst();
  assertThat(ExampleSynthesizer.toJson(s.requestExample(op).orElseThrow()))
      .isEqualTo(ExampleSynthesizer.toJson(new ExampleSynthesizer(model.schemas()).requestExample(op).orElseThrow()));
}
@Test void toJson_twoSpaceIndent_lfAndTrailingNewline() {
  assertThat(ExampleSynthesizer.toJson(Map.of("a", 1))).isEqualTo("{\n  \"a\" : 1\n}\n");
}
```

Note the `toJson` expectation. Jackson 3's default pretty printer writes `"a" : 1` with a space before the colon. If the implementer changes the printer, update the string. The test pins whichever is chosen.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.ExampleSynthesizerTest'`
Expected: compile error, `ExampleSynthesizer` does not exist.

- [ ] **Step 3: Implement**

`ExampleSynthesizer` is a `final` class with a private `Map<String, Schema> schemas` and no mutable state. It does no I/O (the generators package is I/O-free by ArchUnit rule). Use a `switch` over the sealed `Schema` type with no default branch. Depth is an `int` parameter (`refDepth`), not a field.

```java
private Object sample(Schema schema, int refDepth) {
  return switch (schema) {
    case PrimitiveSchema p -> primitive(p);
    case EnumSchema e -> e.values().isEmpty() ? null : enumValue(e);
    case ObjectSchema o -> { var out = new LinkedHashMap<String, Object>(); o.properties().forEach((k, v) -> out.put(k, sample(v, refDepth))); yield out; }
    case ArraySchema a -> List.of(sample(a.items(), refDepth));
    case RefSchema r -> refDepth >= 3 ? new LinkedHashMap<String, Object>() : sample(schemas.get(r.name()), refDepth + 1);
    case OneOfSchema o -> sample(o.options().getFirst(), refDepth);
    case AllOfSchema a -> merge(a.parts(), refDepth);
  };
}
```

Guard the `OneOfSchema` case with an empty-options check (return `null`). Guard the `RefSchema` case with a missing target (return an empty map). Both are reachable from real specs.

`toJson` uses `new ObjectMapper().writerWithDefaultPrettyPrinter()`, which is LF on Linux and macOS. Set the line separator explicitly if the test shows CRLF on Windows.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:core:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(core): deterministic example synthesizer"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-21`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The mcp goldens are unchanged.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: `ExampleSynthesizer` (methods above), `JsonSchemaRenderer` in core, and the `example` component on `RequestBody`, `Response` and `Parameter`.

## Notes for the implementer

- `minimum`, `maximum` and length bounds are not in the v1 model (`PrimitiveSchema` has no bounds). The brief asks for "min/max respected". This ticket does not add them: the synthesizer returns `1` for every integer. Bounds need a separate spec-engine change. Report it if the mock tests need bounds.
- Schema-level `example` (on `components.schemas`) is not captured. Only request, response and parameter examples are.
- `docs` keeps its own `Schemas.sample`. Do not switch the docs generator to `ExampleSynthesizer` in this PR. That would change docs goldens.
