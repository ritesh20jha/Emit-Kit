# GEN-22 · Postman collection generator

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `PostmanGenerator` emits a Postman v2.1 collection (a folder per tag, one request per operation with an example body) and an environment file with `baseUrl` and one auth variable set per security scheme.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-21](GEN-21-example-synthesizer.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-22`

**Spec:** v2 §6.2 (Postman row), §11 · **Flag:** `OUTPUT_POSTMAN` (enforced by CFG-01's config validation and `GeneratorSelection`; this ticket adds no second check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/postman/build.gradle.kts`
- Create: `backend/generators/postman/src/main/java/dev/emitkit/gen/postman/PostmanGenerator.java`
- Create: `backend/generators/postman/src/main/java/dev/emitkit/gen/postman/PostmanCollection.java` (builds the value trees)
- Create: `backend/generators/postman/src/main/java/dev/emitkit/gen/postman/PostmanAuth.java` (security scheme to Postman auth and environment variables)
- Create: `backend/generators/postman/src/main/java/dev/emitkit/gen/postman/package-info.java`
- Create: `backend/generators/postman/src/test/resources/postman/collection.v2.1.0.schema.json` (vendored Postman schema, test-only)
- Create: `backend/generators/postman/src/test/java/dev/emitkit/gen/postman/PostmanGeneratorTest.java`
- Create: `backend/generators/postman/src/test/java/dev/emitkit/gen/postman/PostmanSchemaTest.java`
- Create: `backend/generators/postman/src/test/resources/golden/` (goldens; excluded from PR size)
- Modify: `backend/settings.gradle.kts` (include `generators:postman`)
- Modify: `backend/worker-app/build.gradle.kts` (depend on `:generators:postman`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (register `new PostmanGenerator()`)

## Interfaces

- **Consumes:**
  - `Generator`, `GeneratorContext`, `GeneratedFile`, `FileKind`, `GeneratorId.POSTMAN` (CFG-01).
  - `ExampleSynthesizer.requestExample(Operation)`, `ExampleSynthesizer.toJson(Object)`, `ExampleSynthesizer.responseExample(...)` (GEN-21).
  - GEN-30 is a dependency for the override contract only. This ticket writes no Mustache templates and renders no README, so it does not call `TemplateResolver`. The collection is built as a value tree and written with Jackson.
  - `FixtureSpecs`, `GoldenFiles` (GEN-00 / core testFixtures).
- **Produces:**
  - `PostmanGenerator implements Generator`, id `GeneratorId.POSTMAN`.
  - Files, relative to `{outputDir}`:
    - `postman/collection.json`: Postman Collection v2.1.0.
    - `postman/environment.json`: Postman environment.
  - Both are `FileKind.GENERATED`. No custom stub.
  - Collection `info.schema` is exactly `https://schema.getpostman.com/json/collection/v2.1.0/collection.json`.
  - Folder name is the tag name, in the order `DocsGenerator` uses: declared tags first, then undeclared tags in first-seen order. Operations with no tag are not dropped; they go in a folder named `default`.
  - Request name is `summary` when non-blank, else `operationId`.
  - Path params render as `:name` in `url.path` with a `url.variable` entry `{key, value}` holding the sample value.
  - Query params go in `url.query`. Required ones are enabled. Optional ones are `disabled: true`.
  - Header params go in `header`. A request body adds `Content-Type` from `RequestBody.contentType`.
  - Body is `{"mode": "raw", "raw": <ExampleSynthesizer.toJson>, "options": {"raw": {"language": "json"}}}`. Omitted when there is no request body.
  - URL: `raw` is `{{baseUrl}}` followed by the path and query; `host` is `["{{baseUrl}}"]`.
  - Auth. An operation with no security (`op.security()` empty) gets `{"type": "noauth"}`. Otherwise it uses the first alternative of `op.securityRequirements()`, and each scheme in it maps to one Postman auth type:

| Scheme kind | Postman auth | Environment keys |
|---|---|---|
| `API_KEY` | `apikey`: `key` = paramName, `value` = `{{<scheme>}}`, `in` = `header` or `query` | `<scheme>` (secret) |
| `HTTP` with scheme `bearer` | `bearer`: `token` = `{{<scheme>Token}}` | `<scheme>Token` (secret) |
| `HTTP` with scheme `basic` | `basic`: `username` = `{{<scheme>Username}}`, `password` = `{{<scheme>Password}}` | `<scheme>Username`, `<scheme>Password` (secret) |
| `OAUTH2`, `OPENID_CONNECT` | `bearer`: `token` = `{{<scheme>Token}}` | `<scheme>Token` (secret) |

  - `environment.json`: `{"id": "emitkit-<slug>", "name": "<title> (EmitKit)", "values": [...], "_postman_variable_scope": "environment"}`, where `<slug>` is the title in lower-case kebab case (`NameStrategy.forLanguage(Language.TYPESCRIPT).file(title)`), so the id is stable across runs and needs no ULID. `values` is `baseUrl` (the first server URL, or `http://localhost` when none) then one entry per key in the table, in scheme declaration order. Secret entries have `"value": ""` and `"type": "secret"`.
  - Output is byte-stable: same model, same bytes. Jackson pretty printer, two-space indent, LF, one trailing newline.

## Tasks

### Task 1: Module scaffolding and the collection skeleton

- [ ] **Step 1: Write the failing test**

`backend/generators/postman/src/test/java/dev/emitkit/gen/postman/PostmanGeneratorTest.java`:

```java
class PostmanGeneratorTest {

  private final PostmanGenerator generator = new PostmanGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "multi-tag"})
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test void outputIsByteStable() {
    var m = FixtureSpecs.load("petstore");
    assertThat(generator.generate(m, ctx())).isEqualTo(generator.generate(m, ctx()));
  }
  @Test void idIsPOSTMAN() { assertThat(generator.id()).isEqualTo(GeneratorId.POSTMAN); }
  @Test void emitsCollectionAndEnvironment() {
    assertThat(paths(FixtureSpecs.load("petstore"))).containsExactly("postman/collection.json", "postman/environment.json");
  }
  @Test void infoSchemaIsV21() { /* info.schema == the v2.1.0 URL above */ }
  @Test void folderPerTag_declaredOrderFirst() { /* multi-tag fixture: folder names follow DocsGenerator.groups order */ }
  @Test void requestBodyIsExampleJson() { /* petstore createPet body raw == ExampleSynthesizer.toJson(example) */ }
  @Test void pathParamBecomesColonVariable() { /* /pets/{petId} -> path ["pets", ":petId"], variable petId */ }
  @Test void optionalQueryParamIsDisabled() { /* query entry disabled: true */ }
  @Test void noSecurity_isNoauth() { /* op.security() empty -> auth.type == "noauth" */ }
  @Test void baseUrlIsFirstServer_orLocalhost() { /* no servers -> "http://localhost" */ }
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:postman:test`
Expected: the module does not exist yet, so the build fails with `Project 'generators:postman' not found`. After Step 3 the goldens are created from scratch on the first run with `-Dgolden.update=true`.

- [ ] **Step 3: Implement**

1. `settings.gradle.kts`: add `"generators:postman"` after `"generators:docs"`.
2. `generators/postman/build.gradle.kts`:

```kotlin
plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    implementation(libs.jackson.databind)
    testImplementation(testFixtures(project(":generators:core")))
    testImplementation(libs.json.schema.validator)
}
```

3. `PostmanGenerator.generate`: build the folder list from `model.tags()` and `model.operations()` (same grouping rule as `DocsGenerator.groups`). Build `collection` as a `LinkedHashMap` tree. Write both files with `Json.pretty(...)` (a small `ObjectMapper` wrapper in `PostmanCollection`). Use `FileKind.GENERATED`.
4. Output root: `root = (outputDir with trailing slashes stripped, plus "/" when non-empty) + "postman/"`. Reuse the same rule as `DocsGenerator.docsRoot`, written in this module.
5. Generate goldens for `petstore`, `auth-schemes`, `multi-tag` with `-Dgolden.update=true`. Read every golden file before committing. They are the review surface.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:postman:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(postman): collection and environment skeleton with goldens"`

### Task 2: Requests, bodies and auth

- [ ] **Step 1: Write the failing test**

Add to `PostmanGeneratorTest`:

```java
@Test void authSchemesFixture_apiKeyBecomesApikeyAuth() {
  var env = env("auth-schemes");
  assertThat(env.values()).extracting("key").contains("baseUrl");
  // apiKey scheme: request auth.type == "apikey", key/in from the scheme; environment key == scheme name, type secret
}
@Test void bearerAndBasicSchemes_mapToTheirAuthTypes() { /* bearer -> "bearer" + <scheme>Token; basic -> "basic" + <scheme>Username/<scheme>Password */ }
@Test void firstAlternativeOnly_whenSeveralAlternatives() { /* security-alternatives: uses requirement [0] */ }
@Test void secretsHaveEmptyValues() { /* every type == secret has value "" */ }
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:postman:test --tests 'dev.emitkit.gen.postman.PostmanGeneratorTest'`
Expected: FAIL, auth types not yet written.

- [ ] **Step 3: Implement**

`PostmanAuth` maps `op.securityRequirements()` (first alternative only) and `model.securitySchemes()` to the auth object and the environment entries, using the table above. Write the environment keys in `model.securitySchemes()` order. The request `auth` object uses the same key names.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:postman:test`
Expected: PASS. Update goldens with `-Dgolden.update=true` only after reading the diff.

- [ ] **Step 5: Commit**: `git commit -m "feat(postman): request bodies, params and auth per security scheme"`

### Task 3: Schema validation and worker wiring

- [ ] **Step 1: Write the failing test**

`backend/generators/postman/src/test/java/dev/emitkit/gen/postman/PostmanSchemaTest.java`:

```java
class PostmanSchemaTest {

  private static final JsonSchema SCHEMA = JsonSchemaFactory
      .getInstance(SpecVersion.VersionFlag.V202012)
      .getSchema(PostmanSchemaTest.class.getResourceAsStream("/postman/collection.v2.1.0.schema.json"));

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "multi-tag", "pagination", "enums"})
  void collectionValidatesAgainstPostmanSchema(String fixture) {
    var json = new PostmanGenerator().generate(FixtureSpecs.load(fixture), ctx()).stream()
        .filter(f -> f.path().endsWith("collection.json")).findFirst().orElseThrow().content();
    assertThat(SCHEMA.validate(new ObjectMapper().readTree(json))).isEmpty();
  }
}
```

Note: the Postman v2.1 schema is draft-07. If the `networknt` 1.x factory rejects draft-07 at `V202012`, use `SpecVersion.VersionFlag.V7` and say so in the test comment.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:postman:test --tests 'dev.emitkit.gen.postman.PostmanSchemaTest'`
Expected: FAIL until the vendored schema is in place. The collection itself should already validate after Task 2. A failure here means the collection is wrong, not the test.

- [ ] **Step 3: Implement**

1. Vendor the Postman v2.1.0 schema JSON into `src/test/resources/postman/collection.v2.1.0.schema.json` at the exact published version. Record its source URL and commit SHA in the file's sibling `README.txt` if the license needs it (the schema is MIT-licensed by Postman; keep the header).
2. Wire the generator into worker-app: add `implementation(project(":generators:postman"))` to `worker-app/build.gradle.kts`, and add `new PostmanGenerator()` to the list in `GeneratorRegistry`.
3. `GeneratorRegistry` test: a worker test that asserts `GeneratorId.POSTMAN` resolves to a bean (the CFG-01 `GENERATOR_ERROR` guard).

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:postman:test :worker-app:test --tests '*GeneratorRegistry*'`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(postman): validate collections against the v2.1 schema and register the generator"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-22`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `OUTPUT_POSTMAN` and on when the flag is on (the flag check itself lives in CFG-01).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the two file paths, the auth environment keys table, and `PostmanGenerator` (`GeneratorId.POSTMAN`).
