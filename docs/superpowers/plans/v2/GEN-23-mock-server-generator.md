# GEN-23 · Mock server generator (Hono)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `MockServerGenerator` emits a small Node (Hono) server with one route per operation. Each route returns the operation's example, and request bodies are checked against the spec's JSON Schema, so a valid request gets a 2xx and an invalid body gets a 400.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-21](GEN-21-example-synthesizer.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~850 changed lines (hard limit 1000) · **Branch:** `ticket/gen-23`

**Spec:** v2 §6.2 (Mock row), §11 · **Flag:** `OUTPUT_MOCK` (enforced by CFG-01's config validation and `GeneratorSelection`; this ticket adds no second check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/mock/build.gradle.kts`
- Create: `backend/generators/mock/src/main/java/dev/emitkit/gen/mock/MockServerGenerator.java`
- Create: `backend/generators/mock/src/main/java/dev/emitkit/gen/mock/MockRoutes.java` (route lines per operation)
- Create: `backend/generators/mock/src/main/java/dev/emitkit/gen/mock/MockFiles.java` (`examples.json`, `schemas.json`)
- Create: `backend/generators/mock/src/main/java/dev/emitkit/gen/mock/package-info.java`
- Create: `backend/generators/mock/src/main/resources/templates/mock/` (`package.json.mustache`, `tsconfig.json.mustache`, `server.ts.mustache`, `validate.ts.mustache`, `Dockerfile.mustache`, `README.md.mustache`, and `README.md` in GEN-30 format, documenting the context variables of these templates)
- Create: `backend/generators/mock/src/test/java/dev/emitkit/gen/mock/MockServerGeneratorTest.java`
- Create: `backend/generators/mock/src/test/java/dev/emitkit/gen/mock/MockServerSmokeIT.java`
- Create: `backend/generators/mock/src/test/resources/golden/` (goldens; excluded from PR size)
- Modify: `backend/settings.gradle.kts` (include `generators:mock`)
- Modify: `backend/worker-app/build.gradle.kts`, `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (register `new MockServerGenerator()`)
- Move (shared with GEN-21, already merged): `JsonSchemaRenderer` from `dev.emitkit.gen.core`

## Interfaces

- **Consumes:**
  - `Generator`, `GeneratorContext`, `GeneratedFile`, `FileKind`, `GeneratorId.MOCK` (CFG-01).
  - `ExampleSynthesizer.responseExample(Operation, String status)` and `ExampleSynthesizer.toJson(Object)` (GEN-21).
  - `JsonSchemaRenderer(Map<String, Schema>).render(Schema, String)` (GEN-21, `dev.emitkit.gen.core`).
  - `TemplateResolver` (GEN-30). Templates are rendered through it, so a `.emitkit/templates/mock/*.mustache` override works.
  - `GoldenFiles`, `FixtureSpecs` (core testFixtures).
- **Produces:**
  - `MockServerGenerator implements Generator`, id `GeneratorId.MOCK`.
  - Files under `{outputDir}mock/` (`FileKind.GENERATED`; none are custom stubs):

| Path | Content |
|---|---|
| `mock/package.json` | `"type": "module"`, scripts `build` (`tsc -p .`) and `start` (`node dist/server.js`). Dependencies `hono`, `@hono/node-server`, `ajv`; dev dependencies `typescript`, `@types/node`. All versions pinned exactly. |
| `mock/tsconfig.json` | NodeNext, strict, `resolveJsonModule`, `outDir: dist`, `rootDir: src`. |
| `mock/src/server.ts` | Creates a Hono app, calls `registerRoutes(app)`, serves on `PORT` (default 3000). |
| `mock/src/routes.ts` | One `app.on(METHOD, path, handler)` line per operation, with `{x}` rewritten to `:x`. |
| `mock/src/validate.ts` | `respond(c, operationId, body?)`: validates the body with ajv and returns the example. |
| `mock/src/examples.json` | `{ "<operationId>": { "status": 200, "body": <example> } }`. The first 2xx response with a schema. `body` is `null` when the response has no schema. |
| `mock/src/schemas.json` | `{ "<operationId>": <JSON Schema of the request body> }`. Only operations with a request body. |
| `mock/Dockerfile` | Two stages on `node:20.20.2-bookworm-slim`: build (`npm install`, `npm run build`), then runtime (`npm install --omit=dev`, `node dist/server.js`), `EXPOSE 3000`, `USER node`. |
| `mock/README.md` | How to run, the route list, and the contract version. |

- **Behaviour:**
  - A request matching an operation returns `examples[op].status` with `examples[op].body` as JSON. `Content-Type: application/json`.
  - A request body that fails `schemas[op]` returns `400` with `Content-Type: application/problem+json` and body `{"type":"about:blank","title":"Bad Request","status":400,"errors":[{"path":"<ajv instancePath>","message":"<ajv message>"}]}`.
  - Path and query params are not validated in this ticket (they are not in the brief).
  - Unknown path returns Hono's default 404.
- Route count in `routes.ts` equals the number of operations in the model.

## Tasks

### Task 1: Emit the project skeleton and the example and schema data

- [ ] **Step 1: Write the failing test**

`backend/generators/mock/src/test/java/dev/emitkit/gen/mock/MockServerGeneratorTest.java`:

```java
class MockServerGeneratorTest {

  private final MockServerGenerator generator = new MockServerGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "polymorphism", "reserved-words"})
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test void outputIsByteStable() { /* same model, same bytes */ }
  @Test void idIsMOCK() { assertThat(generator.id()).isEqualTo(GeneratorId.MOCK); }

  @Test void examplesJson_hasOneEntryPerOperation() {
    var examples = json(file("mock/src/examples.json"));
    assertThat(examples.size()).isEqualTo(FixtureSpecs.load("petstore").operations().size());
  }

  @Test void examplesJson_usesFirstTwoXxResponse() { /* createPet 201 body equals ExampleSynthesizer.responseExample */ }
  @Test void schemasJson_onlyOperationsWithBody() { /* listPets (GET) absent; createPet present */ }
  @Test void routesTs_hasOneRoutePerOperation() {
    var model = FixtureSpecs.load("petstore");
    assertThat(count(file("mock/src/routes.ts"), "app.on(")).isEqualTo(model.operations().size());
  }
  @Test void braceParamsBecomeColonParams() { /* "/pets/{petId}" -> "/pets/:petId" in routes.ts */ }
  @Test void packageJson_pinsEveryDependencyExactly() { /* no ^ or ~ or latest in package.json */ }
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:mock:test`
Expected: the module does not exist yet, so the build fails with `Project 'generators:mock' not found`.

- [ ] **Step 3: Implement**

1. `settings.gradle.kts`: add `"generators:mock"`.
2. `build.gradle.kts`:

```kotlin
plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    implementation(libs.jackson.databind)
    testImplementation(testFixtures(project(":generators:core")))
}
```

3. `MockFiles` builds `examples.json` and `schemas.json` with `ExampleSynthesizer` and `JsonSchemaRenderer` (both in core). `ExampleSynthesizer.toJson` writes them. They are data, so they are not Mustache templates.
4. `MockRoutes` renders `routes.ts` lines. The method is upper-case `op.method()`. The path is `op.path()` with each `{name}` replaced by `:name`, by regex `\{([^}]+)}`.
5. The templates in `templates/mock/` are rendered through `TemplateResolver`. Render `package.json`, `tsconfig.json`, `server.ts`, `validate.ts`, `Dockerfile` and `README.md` with the context: `serverName`, `contractVersion`, `routeCount`, `hasBodies` (bool).
6. Generate goldens with `-Dgolden.update=true`. Read every golden file before committing. The example values are the review surface.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:mock:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(mock): project skeleton, examples and request schemas"`

### Task 2: Request validation in validate.ts

- [ ] **Step 1: Write the failing test**

Add to `MockServerGeneratorTest`:

```java
@Test void validateTs_compilesOneAjvValidatorPerBodyOperation() { /* contains ajv.compile for each key of schemas.json */ }
@Test void validateTs_returnsProblemDetailsOn400() { /* body contains "application/problem+json" and status 400 */ }
@Test void validateTs_returnsExampleOn2xx() { /* body contains examples[op].status and c.json(...) */ }
```

Also add a `MockServerSmokeIT` skeleton that is skipped unless `EMITKIT_MOCK_SMOKE=1` (see Task 3):

```java
@Test void validBody_gets2xx_invalidBody_gets400() { /* Task 3 */ }
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:mock:test --tests 'dev.emitkit.gen.mock.MockServerGeneratorTest'`
Expected: FAIL, `validate.ts` does not exist or has no ajv call.

- [ ] **Step 3: Implement**

`validate.ts.mustache`: create one `Ajv` instance with `allErrors: true`. Compile each entry of `schemas.json` once at module load. `respond(c, operationId, body)`:

```ts
export async function respond(c: Context, operationId: string, bodyFor?: unknown) {
  const validator = validators[operationId];
  if (validator && !validator(bodyFor)) {
    return c.json({ type: "about:blank", title: "Bad Request", status: 400,
      errors: (validator.errors ?? []).map(e => ({ path: e.instancePath, message: e.message })) },
      400, { "Content-Type": "application/problem+json" });
  }
  const ex = examples[operationId] ?? { status: 200, body: {} };
  return c.json(ex.body ?? {}, ex.status as StatusCode);
}
```

Import `StatusCode` as a type from `hono/utils/http-status`. Do not cast to a literal.

The route handler reads the body only for operations with a request body: `await c.req.json().catch(() => undefined)`. A body that is not JSON is a validation failure, not a 500.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:mock:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(mock): validate request bodies against the spec schemas"`

### Task 3: Boot the generated server and run smoke requests

- [ ] **Step 1: Write the failing test**

`backend/generators/mock/src/test/java/dev/emitkit/gen/mock/MockServerSmokeIT.java`. It writes the generated files to a temp dir, starts a `GenericContainer` on `node:20.20.2-bookworm-slim` with that dir bind-mounted, and runs `npm install`, `npm run build`, `node dist/server.js` inside it. It maps port 3000 and sends HTTP requests with `java.net.http.HttpClient` from the test (tests may use the network; the generator itself may not).

```java
@Test void validBody_gets2xx_invalidBody_gets400() {
  // POST /pets with {"name":"Rex"} -> 2xx, body equals examples[createPet].body
  // POST /pets with {"name": 5}    -> 400, Content-Type application/problem+json
}
@Test void unknownRoute_gets404() { /* GET /nope -> 404 */ }
```

The test is `@EnabledIfEnvironmentVariable(named = "EMITKIT_MOCK_SMOKE", matches = "1")` so it does not run by default. CI sets it in the mock smoke job.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && EMITKIT_MOCK_SMOKE=1 ./gradlew :generators:mock:test --tests 'dev.emitkit.gen.mock.MockServerSmokeIT'`
Expected: FAIL. `npm install` in the container needs network, and the first run needs the generated server to boot.

- [ ] **Step 3: Implement**

1. Add `testImplementation(libs.testcontainers.junit.jupiter)` to the module's `build.gradle.kts`. The version comes from the Testcontainers BOM in the convention plugin.
2. `Dockerfile` runtime stage must match what the IT runs (`npm install --omit=dev`). The IT runs the same two commands the Dockerfile does, not `docker build`, so the test does not need a Docker-in-Docker build.
3. Wire `MockServerGenerator` into `GeneratorRegistry` (worker-app). Add the worker-app dependency on `:generators:mock`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && EMITKIT_MOCK_SMOKE=1 ./gradlew :generators:mock:test --tests 'dev.emitkit.gen.mock.MockServerSmokeIT' && ./gradlew :worker-app:test --tests '*GeneratorRegistry*'`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "test(mock): boot the generated server and smoke-test it"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-23`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The mock smoke job is green with `EMITKIT_MOCK_SMOKE=1`.
- [ ] The feature is off by default behind `OUTPUT_MOCK` and on when the flag is on (the flag check itself lives in CFG-01).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the file tree under `mock/`, the route and 400 response shapes, and `MockServerGenerator` (`GeneratorId.MOCK`).

## Notes for the implementer

- The smoke test installs npm packages inside the container, so it needs registry access. It is not the toolchain check. The toolchain image has no Hono or ajv. Adding them to the image is a separate decision (GEN-19 does not add them). Report which route you took.
- `examples.json` and `schemas.json` are data files, not templates. Do not render them through Mustache. That keeps JSON escaping out of the template layer.
- The `JsonSchemaRenderer` move is GEN-21's. If it has not landed, stop and report. Do not copy the class.
