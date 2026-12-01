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
- Create: `backend/generators/core/src/main/java/dev/emitkit/gen/core/JsonSchemaRenderer.java` and `Json.java` (both moved with `git mv` from `backend/generators/mcp/src/main/java/dev/emitkit/gen/mcp/`, now public)
- Modify: `backend/generators/mcp/src/main/java/dev/emitkit/gen/mcp/McpGenerator.java` (import the two core classes; no local copies remain)
- Create: `backend/spec-engine/src/test/resources/specs/examples.yaml`
- Test: `backend/generators/core/src/test/java/dev/emitkit/gen/core/ExampleSynthesizerTest.java`, `JsonSchemaRendererTest.java`, `backend/spec-engine/src/test/java/dev/emitkit/spec/parse/ExampleCaptureTest.java`

## Interfaces

- **Consumes:** `ApiModel`, `Operation`, `RequestBody`, `Response`, `Parameter`, `Schema` and its variants (spec-engine); `PrimitiveType` (`STRING`, `INTEGER`, `NUMBER`, `BOOLEAN`).
- **Produces:**

**spec-engine model (`dev.emitkit.spec.model`)**
- `RequestBody(boolean required, String contentType, Schema schema, @Nullable Object example)`. The old 3-argument constructor stays and passes `null`.
- `Response(String status, @Nullable String description, @Nullable Schema schema, @Nullable Object example)`. The old 3-argument constructor stays.
- `Parameter(String name, ParamLocation in, boolean required, Schema schema, @Nullable String description, @Nullable Object example)`. The old 5-argument constructor stays.
- `example` holds the media type's `example` (for a parameter, the parameter's own `example`), or the `value` of the first entry of `examples` whose `value` is not null, as a plain Java value (`Map`, `List`, `String`, `Number`, `Boolean`). `null` when the spec gives none. An `examples` entry with no inline value (an unresolved `$ref` or an `externalValue`) is skipped; the mapper never fetches anything.
- Compatibility: `ApiModelJson` snapshots written before this ticket have no `example`; they read back with `null`. A change to an example alone is not a spec diff (`OperationDiffer` compares fields one by one, not whole records).

**generators/core (`dev.emitkit.gen.core`)**
- `public final class ExampleSynthesizer`
  - `public ExampleSynthesizer(Map<String, Schema> schemas)`
  - `public Optional<Object> requestExample(Operation op)`: the request body's `example` when not null, else `synthesize(body.schema())`. Empty when the op has no request body.
  - `public Optional<Object> responseExample(Operation op, String status)`: the response's `example` when not null, else `synthesize(schema)`. Empty when the status is absent or the response has no schema.
  - `public Object synthesize(Schema schema)`: schema-only path. Never null for a non-null schema, except an `EnumSchema` with no values (returns `null`).
  - `public static String toJson(Object value)`: `Json.write(value)` plus one trailing `\n`. Two-space indent, `"key": value`, one array item per line, `{}` and `[]` for empty values, LF only, map order preserved. No Jackson, so the bytes do not depend on a library version.
- `public final class Json` (moved from mcp, no behaviour change): `public static String write(Object value)` and `public static String quote(String value)`.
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
| enum | first value, parsed as its primitive type (`STRING` keeps text; `INTEGER` becomes `Integer` or `Long`; `NUMBER` becomes `Double`; `BOOLEAN` parses). A value that does not parse stays a string |
| object | every property, in model order, each synthesized |
| array | one item: `List.of(synthesize(items))` |
| oneOf | the first option |
| allOf | the maps of all parts, merged in part order, later keys overwrite |
| ref | the target schema, expanded at most 3 refs deep on the current path. A ref beyond the third returns an empty map `{}`, except a ref to a primitive or enum schema, which always expands |

Nullable schemas yield the same sample as non-nullable ones.

## Tasks

### Task 1: Spec examples into the model

- [ ] **Step 1: Write the failing test**

`backend/spec-engine/src/test/resources/specs/examples.yaml` (OpenAPI 3.0.3, one tag), loaded with `Fixtures.read("examples.yaml")` like `SpecParserOperationsTest`:

```yaml
openapi: 3.0.3
info: {title: Examples, version: 1.0.0}
paths:
  /pets:
    get:
      operationId: listPets
      parameters:
        - {name: limit, in: query, schema: {type: integer}, example: 25}
      responses:
        '200':
          description: ok
          content:
            application/json:
              schema: {type: array, items: {$ref: '#/components/schemas/Pet'}}
              example: [{name: Rex, age: 3}]
    post:
      operationId: createPet
      requestBody:
        content:
          application/json:
            schema: {$ref: '#/components/schemas/Pet'}
            examples:
              a: {value: {name: Fido, age: 2}}
              b: {value: {name: Max, age: 4}}
      responses:
        '201': {description: created}
  /pets/{id}:
    get:
      operationId: getPet
      parameters:
        - {name: id, in: path, required: true, schema: {type: string}}
      responses:
        '200':
          description: ok
          content:
            application/json:
              schema: {$ref: '#/components/schemas/Pet'}
components:
  schemas:
    Pet:
      type: object
      properties:
        name: {type: string}
        age: {type: integer}
```

`ExampleCaptureTest` (package `dev.emitkit.spec.parse`, a `private Operation op(String id)` helper that parses `examples.yaml` with `new SpecParser()` and returns the operation):

```java
@Test void responseExample_isTheMediaTypeExample() {
  assertThat(op("listPets").responses().get("200").example())
      .isEqualTo(List.of(Map.of("name", "Rex", "age", 3)));
}
@Test void requestBodyExample_isTheFirstExamplesValue() {
  assertThat(op("createPet").requestBody().example()).isEqualTo(Map.of("name", "Fido", "age", 2));
}
@Test void parameterExample_isCaptured() {
  assertThat(op("listPets").parameters().getFirst().example()).isEqualTo(25);
}
@Test void noExample_isNullEverywhere() {
  assertThat(op("getPet").responses().get("200").example()).isNull();
  assertThat(op("getPet").parameters().getFirst().example()).isNull();
  assertThat(op("createPet").responses().get("201").example()).isNull();
}
@Test void snapshotRoundTrip_keepsExamples() {
  var model = new SpecParser().parse(Fixtures.read("examples.yaml")).model();
  assertThat(ApiModelJson.fromJson(ApiModelJson.toJson(model))).isEqualTo(model);
}
@Test void snapshotWithoutExampleField_readsBackAsNull() {
  var model = new SpecParser().parse(Fixtures.read("examples.yaml")).model();
  var mapper = JsonMapper.builder().build();                       // tools.jackson (Jackson 3)
  var tree = mapper.readTree(ApiModelJson.toJson(model));
  tree.findParents("example").forEach(n -> ((ObjectNode) n).remove("example"));
  var legacy = ApiModelJson.fromJson(mapper.writeValueAsString(tree));
  assertThat(legacy.operations()).allSatisfy(o -> {
    if (o.requestBody() != null) assertThat(o.requestBody().example()).isNull();
  });
}
@Test void exampleOnlyChange_isNotASpecDiff() {
  var before = new SpecParser().parse(Fixtures.read("examples.yaml")).model();
  var after = new SpecParser().parse(Fixtures.read("examples.yaml").replace("Fido", "Spot")).model();
  var diff = new SpecDiffer().diff(before, after);
  assertThat(diff.added()).isEmpty();
  assertThat(diff.removed()).isEmpty();
  assertThat(diff.modified()).isEmpty();
}
@Test void oldArityConstructors_stillWork() {
  var string = new PrimitiveSchema(PrimitiveType.STRING, null, false, null);
  assertThat(new RequestBody(true, "application/json", string).example()).isNull();
  assertThat(new Response("200", null, string).example()).isNull();
  assertThat(new Parameter("id", ParamLocation.PATH, true, string, null).example()).isNull();
}
```

The legacy-snapshot test removes every serialised `"example"` property before reading the JSON back, which is what a pre-GEN-21 snapshot looks like (`JsonMapper`, `ObjectNode`: `tools.jackson.databind`). `SpecDiffer.diff(before, after)` returns `SpecDiff(added, removed, modified)`.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :spec-engine:test --tests 'dev.emitkit.spec.parse.ExampleCaptureTest'`
Expected: compile error, `example()` does not exist.

- [ ] **Step 3: Implement**

1. Add `@Nullable Object example` as the last component of `RequestBody`, `Response` and `Parameter`. Add the old arity as a secondary constructor that calls the canonical one with `null`. Keep `Objects.requireNonNull` checks in the canonical constructor as they are.
2. In `OperationMapper`, three sites build the records: `new Parameter(...)` in `addParameters` (line ~176; read `p.getExample()`, else the first `p.getExamples()` entry with a value), `new RequestBody(...)` in `requestBody` (line ~220) and `new Response(...)` in `responses` (line ~272; `responseSchema` already picks the media type with `preferredContentType`, so read the example from the same media type). For a media type: `mediaType.getExample()` first; when null, the first entry of `mediaType.getExamples()` whose `getValue()` is not null. Put this in one private helper `exampleOf(MediaType)` and one `exampleOf(io.swagger.v3.oas.models.parameters.Parameter)`.
3. swagger-parser returns Jackson 2 nodes or plain values. Convert with `io.swagger.v3.core.util.Json.mapper().convertValue(value, Object.class)` (the same swagger-core package `SpecParser` already imports `Yaml` from), so the model holds only `Map`, `List`, `String`, `Number` and `Boolean`. Swagger objects and Jackson 2 types must not enter the model: the module's own mapper is Jackson 3 and cannot serialise them.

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
  var list = new JsonSchemaRenderer(model.schemas()).render(new ArraySchema(new RefSchema("Pet", false, null), false, null), null);
  var pet = (Map<?, ?>) list.get("items");
  assertThat(pet).containsKey("properties");
  assertThat(pet).doesNotContainKey("$ref");
  assertThat(((Map<?, ?>) pet.get("properties")).keySet()).containsExactly("id", "name", "tag");
}
@Test void json_writesTwoSpaceIndentAndKeepsMapOrder() {
  var value = new LinkedHashMap<String, Object>();
  value.put("b", List.of(1, 2));
  value.put("a", Map.of());
  assertThat(Json.write(value)).isEqualTo("{\n  \"b\": [\n    1,\n    2\n  ],\n  \"a\": {}\n}");
}
```

The mcp goldens are the regression proof for both moves. They must not change in this task. Do not add a new core golden for the renderer.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.JsonSchemaRendererTest'`
Expected: compile error, `JsonSchemaRenderer` is not in core.

- [ ] **Step 3: Implement**

1. `git mv` the mcp `JsonSchemaRenderer.java` and `Json.java` to `generators/core/src/main/java/dev/emitkit/gen/core/`. Change their package to `dev.emitkit.gen.core`. Make both classes, `JsonSchemaRenderer`'s constructor and `render(Schema, String)`, and `Json.write` / `Json.quote` `public`. Keep the `Pattern` constants private. `render` keeps its own cycle rule (a ref already being expanded on the path renders `{}`); it is unrelated to the synthesizer's depth rule.
2. In `McpGenerator` (and any other mcp class that calls `Json.` or `JsonSchemaRenderer`), import the core classes. Nothing named `Json` or `JsonSchemaRenderer` stays in the mcp package.
3. No new Gradle dependency: both classes use only spec-engine and the JDK.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:core:test :generators:mcp:test`
Expected: PASS. The mcp goldens are unchanged. The golden diff is empty.

- [ ] **Step 5: Commit**: `git commit -m "refactor(core): move JsonSchemaRenderer from mcp to core"`

### Task 3: ExampleSynthesizer

- [ ] **Step 1: Write the failing test**

`backend/generators/core/src/test/java/dev/emitkit/gen/core/ExampleSynthesizerTest.java`. Helpers at the bottom of the class: `prim(PrimitiveType, String format)` builds a `PrimitiveSchema` (`nullable` false); `op(RequestBody body, Map<String, Response> responses)` builds an `Operation` with the 12-argument constructor (`"op"`, false, `"POST"`, `"/x"`, `"t"`, null, null, `List.of()`, body, responses, `List.of()`, false); `synth(String format)` is `new ExampleSynthesizer(Map.of()).synthesize(prim(STRING, format))`.

```java
@Test void specExampleWins_overSynthesis() {
  var body = new RequestBody(true, "application/json", prim(STRING, null), Map.of("name", "Rex"));
  assertThat(new ExampleSynthesizer(Map.of()).requestExample(op(body, Map.of()))).contains(Map.of("name", "Rex"));
}
@Test void requestExample_emptyWhenNoBody() {
  assertThat(new ExampleSynthesizer(Map.of()).requestExample(op(null, Map.of()))).isEmpty();
}
@Test void responseExample_usesSpecExampleThenSchemaThenEmpty() {
  var responses = Map.of(
      "200", new Response("200", null, prim(INTEGER, null), "given"),
      "201", new Response("201", null, prim(INTEGER, null), null),
      "204", new Response("204", null, null, null));
  var s = new ExampleSynthesizer(Map.of());
  assertThat(s.responseExample(op(null, responses), "200")).contains("given");
  assertThat(s.responseExample(op(null, responses), "201")).contains(1);
  assertThat(s.responseExample(op(null, responses), "204")).isEmpty();
  assertThat(s.responseExample(op(null, responses), "404")).isEmpty();
}
@Test void stringFormats_useFixedValues() {
  assertThat(synth("date-time")).isEqualTo("2026-01-01T00:00:00Z");
  assertThat(synth("date")).isEqualTo("2026-01-01");
  assertThat(synth("uuid")).isEqualTo("00000000-0000-4000-8000-000000000000");
  assertThat(synth("email")).isEqualTo("user@example.com");
  assertThat(synth("uri")).isEqualTo("https://example.com/");
  assertThat(synth("hostname")).isEqualTo("string");
  assertThat(synth(null)).isEqualTo("string");
}
@Test void enum_takesFirstValueAsItsType() {
  var s = new ExampleSynthesizer(Map.of());
  assertThat(s.synthesize(new EnumSchema(STRING, List.of("a", "b"), false, null))).isEqualTo("a");
  assertThat(s.synthesize(new EnumSchema(INTEGER, List.of("7", "8"), false, null))).isEqualTo(7);
  assertThat(s.synthesize(new EnumSchema(INTEGER, List.of("abc"), false, null))).isEqualTo("abc");
  assertThat(s.synthesize(new EnumSchema(STRING, List.of(), false, null))).isNull();
}
@Test void arrayHasOneItem() {
  assertThat(new ExampleSynthesizer(Map.of()).synthesize(new ArraySchema(prim(INTEGER, null), false, null))).isEqualTo(List.of(1));
}
@Test void primitives_integerOne_numberOnePointZero_booleanTrue() {
  var s = new ExampleSynthesizer(Map.of());
  assertThat(s.synthesize(prim(INTEGER, null))).isEqualTo(1);
  assertThat(s.synthesize(prim(NUMBER, null))).isEqualTo(1.0);
  assertThat(s.synthesize(prim(BOOLEAN, null))).isEqualTo(true);
}
@Test void objectKeepsModelOrder() {
  var props = new LinkedHashMap<String, Schema>();
  props.put("b", prim(STRING, null));
  props.put("a", prim(INTEGER, null));
  var out = (Map<?, ?>) new ExampleSynthesizer(Map.of()).synthesize(new ObjectSchema(props, Set.of(), null, false, null));
  assertThat(out.keySet()).containsExactly("b", "a");
}
@Test void oneOfTakesFirstOption_allOfMergesParts() { /* oneOf [string, integer] -> "string"; allOf [{a:string},{b:integer}] -> {a:"string", b:1}; empty oneOf -> null */ }
@Test void refDepthCutAtThree() {
  // A { b: ref B }, B { a: ref A }. synthesize(ref A): A{b: B{a: A{b: B{...}}}}: three refs expand, the fourth is {}.
  var a = new ObjectSchema(Map.of("b", new RefSchema("B", false, null)), Set.of(), null, false, null);
  var b = new ObjectSchema(Map.of("a", new RefSchema("A", false, null)), Set.of(), null, false, null);
  var out = new ExampleSynthesizer(Map.of("A", a, "B", b)).synthesize(new RefSchema("A", false, null));
  assertThat(ExampleSynthesizer.toJson(out)).isEqualTo("{\n  \"b\": {\n    \"a\": {\n      \"b\": {}\n    }\n  }\n}\n");
}
@Test void missingRefTarget_isEmptyMap() { /* RefSchema("Nope") -> {} */ }
@Test void sameSpec_sameJsonBytes() {
  var model = FixtureSpecs.load("petstore");
  var createPet = model.operations().stream().filter(o -> o.operationId().equals("createPet")).findFirst().orElseThrow();
  var first = ExampleSynthesizer.toJson(new ExampleSynthesizer(model.schemas()).requestExample(createPet).orElseThrow());
  var second = ExampleSynthesizer.toJson(new ExampleSynthesizer(model.schemas()).requestExample(createPet).orElseThrow());
  assertThat(first).isEqualTo(second).isEqualTo("{\n  \"id\": 1,\n  \"name\": \"string\",\n  \"tag\": \"string\"\n}\n");
}
@Test void toJson_twoSpaceIndent_lfAndTrailingNewline() {
  assertThat(ExampleSynthesizer.toJson(Map.of("a", 1))).isEqualTo("{\n  \"a\": 1\n}\n");
}
```

`refDepthCutAtThree` counts the root ref as the first: A (1), B (2), A (3), then the ref to B is the fourth and is `{}`. `Map.of` with two or more keys has no fixed order, so the `refDepthCutAtThree` objects have one key each.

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

`requestExample` and `responseExample` return `Optional.ofNullable(...)`: `synthesize` can return `null` (an enum with no values, an empty `oneOf`). `allOf` merge: start with an empty `LinkedHashMap`, `putAll` every part whose sample is a `Map`, ignore the others. Enum values: try `Integer.parseInt`, then `Long.parseLong` for `INTEGER`, `Double.parseDouble` for `NUMBER`, `Boolean.parseBoolean` for `BOOLEAN`; on `NumberFormatException` keep the string. `toJson` is `Json.write(value) + "\n"`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:core:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(core): deterministic example synthesizer"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-21`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The mcp goldens are unchanged.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: `ExampleSynthesizer` (methods above), `JsonSchemaRenderer` and `Json` in core, and the `example` component on `RequestBody`, `Response` and `Parameter`.

## Notes for the implementer

- `minimum`, `maximum` and length bounds are not in the v1 model (`PrimitiveSchema` has no bounds). The brief asks for "min/max respected". This ticket does not add them: the synthesizer returns `1` for every integer. Bounds need a separate spec-engine change. Report it if the mock tests need bounds.
- Schema-level `example` (on `components.schemas`) is not captured. Only request, response and parameter examples are.
- `docs` keeps its own `Schemas.sample`. Do not switch the docs generator to `ExampleSynthesizer` in this PR. That would change docs goldens.
