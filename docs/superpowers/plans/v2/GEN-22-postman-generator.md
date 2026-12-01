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
  - From GEN-21: `new ExampleSynthesizer(model.schemas())` with `requestExample(Operation)` (`Optional<Object>`), `synthesize(Schema)` and `static toJson(Object)`; the `example` component on `Parameter` (null when the spec has none); and `dev.emitkit.gen.core.Json.write(Object)`, the deterministic JSON writer both files use.
  - From GEN-30: nothing is called. This ticket writes no Mustache templates (the collection is a value tree), so it uses neither `Templates` nor `TemplateOverrides` and adds no `templates/postman/README.md`. `Generator.templateName()` defaults to `postman`; nothing reads it. The Depends line stays as the brief has it.
  - `FixtureSpecs`, `GoldenFiles` (GEN-00 / core testFixtures).
- **Produces:**
  - `PostmanGenerator implements Generator`, id `GeneratorId.POSTMAN`.
  - Files, relative to `{outputDir}`:
    - `postman/collection.json`: Postman Collection v2.1.0.
    - `postman/environment.json`: Postman environment.
  - Both are `FileKind.GENERATED`. No custom stub.
  - Collection `info.schema` is exactly `https://schema.getpostman.com/json/collection/v2.1.0/collection.json`.
  - Folder name is the tag name, in the order `DocsGenerator.groups` uses: declared tags first, then undeclared tags in first-seen order. A tag with no operation gets no folder. `OperationMapper` already gives an untagged operation the tag `default`, so none is dropped.
  - Request name is `summary` when non-blank, else `operationId`.
  - Sample value of a parameter: `Parameter.example()` when not null, else `synthesize(schema)`. A string, number or boolean becomes `String.valueOf`; an array uses its first item; anything else becomes the empty string.
  - Path params render as `:name` in `url.path` with a `url.variable` entry `{key, value}` holding the sample value.
  - Query params go in `url.query` as `{key, value}`. Required ones are enabled. Optional ones add `"disabled": true`.
  - Header params go in `header` as `{key, value}`. A request body adds `Content-Type` from `RequestBody.contentType`.
  - Body, by `RequestBody.contentType`: a JSON type (`application/json` or `*+json`) gives `{"mode": "raw", "raw": <ExampleSynthesizer.toJson(example)>, "options": {"raw": {"language": "json"}}}`; `application/x-www-form-urlencoded` gives `{"mode": "urlencoded", "urlencoded": [{key, value}]}` and `multipart/form-data` gives `{"mode": "formdata", "formdata": [{key, value, "type": "text"}]}`, both from the top-level entries of an object example (values as above); any other type gives `{"mode": "raw", "raw": <the example as text>}`. Omitted when there is no request body.
  - URL: `raw` is `{{baseUrl}}` followed by the path (`:name` form) and the enabled query as `?k=v&k2=v2`; `host` is `["{{baseUrl}}"]`; `path` holds the segments without the leading slash.
  - Auth. An operation with no security (`op.security()` empty) gets `{"type": "noauth"}`. Otherwise `auth` comes from the first scheme of the first alternative of `op.securityRequirements()` (Postman holds one auth per request; further schemes of that alternative only keep their environment keys). Every `auth` block uses the v2.1 attribute-array form: `{"type": "bearer", "bearer": [{"key": "token", "value": "{{petAuthToken}}", "type": "string"}]}`. The object form (`"bearer": {"token": "..."}`) fails the official schema. Mapping:

| Scheme kind | Postman auth | Environment keys |
|---|---|---|
| `API_KEY` | `apikey`: `key` = paramName, `value` = `{{<scheme>}}`, `in` = `header` or `query` | `<scheme>` (secret) |
| `HTTP` with scheme `bearer` | `bearer`: `token` = `{{<scheme>Token}}` | `<scheme>Token` (secret) |
| `HTTP` with scheme `basic` | `basic`: `username` = `{{<scheme>Username}}`, `password` = `{{<scheme>Password}}` | `<scheme>Username`, `<scheme>Password` (secret) |
| `OAUTH2`, `OPENID_CONNECT` | `bearer`: `token` = `{{<scheme>Token}}` | `<scheme>Token` (secret) |
| `HTTP` with any other scheme | as `bearer` | `<scheme>Token` (secret) |

  An `API_KEY` scheme with `in` = `cookie` has no Postman auth form: the request gets a header `Cookie: <paramName>={{<scheme>}}` and `auth` is `{"type": "noauth"}`. Its environment key stays `<scheme>`.

  - `environment.json`: `{"id": "emitkit-<slug>", "name": "<title> (EmitKit)", "values": [...], "_postman_variable_scope": "environment"}`, where `<slug>` is the title in lower-case kebab case (`NameStrategy.forLanguage(Language.TYPESCRIPT).file(title)`), so the id is stable across runs and needs no ULID. `values` is `baseUrl` (the first server URL, or `http://localhost` when none) then one entry per key in the table, in scheme declaration order. Every entry is `{key, value, type, enabled: true}`: `baseUrl` has `"type": "default"`; secret entries have `"value": ""` and `"type": "secret"`. Secrets are never filled in.
  - Output is byte-stable: same model, same bytes. Both files are written with `ExampleSynthesizer.toJson(tree)` (two-space indent, LF, one trailing newline); the trees are `LinkedHashMap` and `List`, so key order is fixed.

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
    assertThat(paths(FixtureSpecs.load("petstore"))).containsExactly(".emitkit/postman/collection.json", ".emitkit/postman/environment.json");
  }
  @Test void infoSchemaIsV21() { /* info.schema == the v2.1.0 URL above */ }
  @Test void folderPerTag_declaredOrderFirst() { /* multi-tag fixture: folder names follow DocsGenerator.groups order */ }
  @Test void requestBodyIsExampleJson() { /* petstore createPet body raw == ExampleSynthesizer.toJson(example) */ }
  @Test void pathParamBecomesColonVariable() { /* /pets/{petId} -> path ["pets", ":petId"], variable petId */ }
  @Test void optionalQueryParamIsDisabled() { /* query entry disabled: true */ }
  @Test void noSecurity_isNoauth() { /* op.security() empty -> auth.type == "noauth" */ }
  @Test void tagWithNoOperations_getsNoFolder() { /* a declared tag with no ops is absent */ }
  @Test void parameterExample_beatsSynthesizedValue() { /* Parameter.example 25 -> query/path value "25" */ }
  @Test void formBodies_useUrlencodedAndFormdataModes() { /* application/x-www-form-urlencoded -> mode urlencoded; multipart/form-data -> mode formdata with type text */ }
  // ctx(): new GeneratorContext(".emitkit/", "1.2.3", new PackageNames(null, null, null, null, null), List.of(), Optional.empty())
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
    testImplementation(testFixtures(project(":generators:core")))
    testImplementation(libs.json.schema.validator)
}
```

3. `PostmanGenerator.generate`: build the folder list from `model.tags()` and `model.operations()` (same grouping rule as `DocsGenerator.groups`). Build `collection` and the environment as `LinkedHashMap` / `List` trees in `PostmanCollection`. Write both files with `ExampleSynthesizer.toJson(tree)`. Use `FileKind.GENERATED`. No Jackson in this module's main code.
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
@Test void secretsHaveEmptyValues() { /* every type == secret has value "" and enabled true */ }
@Test void authAttributesAreArrays() { /* apikey/bearer/basic hold arrays of {key,value,type:"string"} */ }
@Test void cookieApiKey_becomesCookieHeaderAndNoauth() { /* in=cookie -> header Cookie: name={{scheme}}, auth noauth, env key still present */ }
@Test void environmentNeverHoldsASecretValue() { /* auth-schemes: every secret entry value is "" */ }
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

`backend/generators/postman/src/test/java/dev/emitkit/gen/postman/PostmanSchemaTest.java`. The vendored file is the official schema, fetched from `https://schema.getpostman.com/json/collection/v2.1.0/collection.json` (about 40 KB; the URL redirects, so use `curl -L`). It is JSON Schema **draft-04** (`"$schema": "http://json-schema.org/draft-04/schema#"`, `id` instead of `$id`), so the factory is `V4`, not `V202012`. The test passes the document as a string with `InputFormat.JSON`, the way `McpGeneratorTest` does, so the postman module needs no Jackson dependency.

```java
class PostmanSchemaTest {

  private static final JsonSchema SCHEMA = load();

  private static JsonSchema load() {
    try (var in = PostmanSchemaTest.class.getResourceAsStream("/postman/collection.v2.1.0.schema.json")) {
      return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V4).getSchema(in);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "multi-tag", "pagination", "enums"})
  void collectionValidatesAgainstPostmanSchema(String fixture) {
    var json = new PostmanGenerator().generate(FixtureSpecs.load(fixture), ctx()).stream()
        .filter(f -> f.path().endsWith("collection.json")).findFirst().orElseThrow().content();
    assertThat(SCHEMA.validate(json, InputFormat.JSON)).isEmpty();
  }

  @Test void schemaRejectsObjectStyleAuth_soTheCheckProvesSomething() {
    var bad = "{\"info\":{\"name\":\"x\",\"schema\":\"https://schema.getpostman.com/json/collection/v2.1.0/collection.json\"},"
        + "\"item\":[{\"name\":\"r\",\"request\":{\"method\":\"GET\",\"url\":\"http://x\",\"auth\":{\"type\":\"bearer\",\"bearer\":{\"token\":\"t\"}}}}]}";
    assertThat(SCHEMA.validate(bad, InputFormat.JSON)).isNotEmpty();
  }
}
```

(The draft-04 schema was checked by hand against a sample collection of this shape: array-form `apikey`, `bearer`, `basic` and `noauth` pass, the object form fails. The nested `"id": "#/definitions/..."` keys are fragment-only, which networknt 1.5.9 resolves. If it does not, stop and report it; do not loosen the schema.)

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:postman:test --tests 'dev.emitkit.gen.postman.PostmanSchemaTest'`
Expected: FAIL until the vendored schema is in place. The collection itself should already validate after Task 2. A failure here means the collection is wrong, not the test.

- [ ] **Step 3: Implement**

1. Download the Postman v2.1.0 schema into `src/test/resources/postman/collection.v2.1.0.schema.json` unchanged (`curl -sSL https://schema.getpostman.com/json/collection/v2.1.0/collection.json`). Commit it as is, no edits; it is test-only and is not shipped. Put the source URL and the download date in the PR description.
2. Wire the generator into worker-app: add `implementation(project(":generators:postman"))` to `worker-app/build.gradle.kts`, and add `new PostmanGenerator()` to the list in `GeneratorRegistry`.
3. Registry test: `assertThat(new GeneratorRegistry().require(GeneratorId.POSTMAN)).isInstanceOf(PostmanGenerator.class)` (`require` is CFG-01's; it throws `GENERATOR_ERROR` for an unregistered id). Add it to the existing registry test class in `backend/worker-app/src/test/java/dev/emitkit/worker/steps/`; find it with `grep -rl GeneratorRegistry backend/worker-app/src/test`.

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
