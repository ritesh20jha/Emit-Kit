# GEN-23 · Mock server generator (Hono)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `MockServerGenerator` emits a small Node (Hono) server with one route per operation. Each route returns the operation's example, and request bodies are checked against the spec's JSON Schema, so a valid request gets a 2xx and an invalid body gets a 400. A smoke test boots the generated server in the toolchain image, offline.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-21](GEN-21-example-synthesizer.md), [GEN-30](GEN-30-template-resolver.md), [GEN-19](GEN-19-toolchain-v2.md) · **Size budget:** ~850 changed lines (hard limit 1000) · **Branch:** `ticket/gen-23`

**Spec:** v2 §6.2 (Mock row), §11 · **Flag:** `OUTPUT_MOCK` (enforced by CFG-01's config validation and `GeneratorSelection`; this ticket adds no second check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/mock/build.gradle.kts`
- Create: `backend/generators/mock/src/main/java/dev/emitkit/gen/mock/MockServerGenerator.java`
- Create: `backend/generators/mock/src/main/java/dev/emitkit/gen/mock/MockData.java` (builds the contents of `examples.json` and `schemas.json`)
- Create: `backend/generators/mock/src/main/java/dev/emitkit/gen/mock/MockRoutes.java` (route list: ordering, path rewrite)
- Create: `backend/generators/mock/src/main/java/dev/emitkit/gen/mock/package-info.java`
- Create: `backend/generators/mock/src/main/resources/templates/mock/` with `package.json.mustache`, `tsconfig.json.mustache`, `server.ts.mustache`, `routes.ts.mustache`, `validate.ts.mustache`, `Dockerfile.mustache`, `README.md.mustache`, and `README.md` (the GEN-30 context-variable README for these templates)
- Create: `backend/generators/mock/src/test/java/dev/emitkit/gen/mock/MockServerGeneratorTest.java`, `MockTemplateReadmeTest.java`
- Create: `backend/generators/mock/src/test/resources/golden/` (goldens; excluded from PR size)
- Create: `backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/MockServerSmokeIT.java`
- Create: `backend/generators/compile-tests/src/test/resources/mock/smoke.mjs` (the request script that runs inside the container)
- Modify: `backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/ToolchainContainer.java` (adds `runScript`)
- Modify: `backend/generators/compile-tests/build.gradle.kts` (`testImplementation(project(":generators:mock"))`)
- Modify: `backend/settings.gradle.kts` (include `generators:mock`)
- Modify: `backend/worker-app/build.gradle.kts`, `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (register `new MockServerGenerator()`)

## Interfaces

- **Consumes:**
  - `Generator`, `GeneratorContext`, `GeneratedFile`, `FileKind`, `GeneratorId.MOCK` (CFG-01).
  - From GEN-21 (all in `dev.emitkit.gen.core`): `new ExampleSynthesizer(model.schemas())` with `responseExample(Operation, String status)`; `static toJson(Object)`; `Json.write` / `Json.quote`; `JsonSchemaRenderer(Map<String, Schema>).render(Schema, @Nullable String)`. The `example` component on `RequestBody` and `Response` (filled by the real parser).
  - From GEN-30: `Templates.forGenerator("mock", ctx.templateOverrides())` and `render(template, context)` (override first, then the built-in). `MOCK` derives the template folder `mock` by the SPI default `templateName()`. `TemplateReadme` (core testFixtures) for the README test. `ctx.templateOverrides()` is read, never constructed here.
  - From GEN-19: the toolchain image `emitkit/toolchain:2` carries `hono@4.6.14`, `@hono/node-server@1.13.7`, `ajv@8.17.1`, `ajv-formats@3.0.1`, `typescript@5.9.3` and `@types/node@20.19.43`, resolvable from `/work` through `/node_modules`, with no network. The generated `package.json` pins exactly these versions. If GEN-19 had to change one, change the constants here to match.
  - `GoldenFiles`, `FixtureSpecs` (core testFixtures); `ToolchainContainer` (compile-tests, GEN-12).
- **Produces:**
  - `MockServerGenerator implements Generator`, id `GeneratorId.MOCK`.
  - Files under `{outputDir}mock/` (outputDir normalised like `DocsGenerator.docsRoot`: trailing slashes trimmed, one `/` added when not empty). All `FileKind.GENERATED`; none are custom stubs:

| Path | Content |
|---|---|
| `mock/package.json` | `"type": "module"`, scripts `build` (`tsc -p .`) and `start` (`node dist/server.js`). Dependencies `hono` 4.6.14, `@hono/node-server` 1.13.7, `ajv` 8.17.1, `ajv-formats` 3.0.1; dev dependencies `typescript` 5.9.3, `@types/node` 20.19.43. Exact versions, no `^` or `~`. |
| `mock/tsconfig.json` | target ES2022, `module` and `moduleResolution` NodeNext, `strict`, `resolveJsonModule`, `skipLibCheck`, `outDir` `dist`, `rootDir` `src`, `include` `["src"]`. |
| `mock/src/server.ts` | Creates the Hono app, calls `registerRoutes(app)`, serves on `PORT` (default 3000) with `@hono/node-server`. |
| `mock/src/routes.ts` | `registerRoutes(app)` with one line per operation: `app.on("POST", "/pets/:petId", (c) => respond(c, "createPet"));`. |
| `mock/src/validate.ts` | `respond(c, operationId)`: validates the body with ajv when the operation has a schema, then returns the example. |
| `mock/src/examples.json` | `{ "<operationId>": { "status": <int>, "body": <example or null> } }`, one entry per operation. |
| `mock/src/schemas.json` | `{ "<operationId>": { "required": <bool>, "schema": <JSON Schema> } }`. Only operations whose request body has a JSON content type. |
| `mock/Dockerfile` | Two stages on `node:20.20.2-bookworm-slim`: build (`npm install`, `npm run build`), then runtime (`npm install --omit=dev`, copy `dist`, `USER node`, `EXPOSE 3000`, `CMD ["node", "dist/server.js"]`). |
| `mock/README.md` | How to run (`npm install`, `npm run build`, `npm start`, or the Dockerfile), the route table, the 400 shape. |

  - **Example selection** (`examples.json`): `status` is the first response key of the operation, in declaration order, that matches `2\d\d` (the key `2XX` counts as `200`); `200` when there is none. `body` is `ExampleSynthesizer.responseExample(op, thatKey)`: the spec's example, else synthesized from the schema, else `null` when the response has no content.
  - **Handler behaviour:**
    - A request that matches an operation returns `status` and the `body` as JSON (`Content-Type: application/json`). A `null` body, and any 204 or 205, return no body.
    - If the operation has a schema in `schemas.json`: an absent or empty body is accepted only when `required` is false; a body that is not JSON, or fails ajv, returns `400` with `Content-Type: application/problem+json` and `{"type":"about:blank","title":"Bad Request","status":400,"errors":[{"path":"<ajv instancePath>","message":"<ajv message>"}]}`. Never a 500.
    - Path, query and header parameters are not validated (not in the brief). Unknown path: Hono's default 404.
  - **Route order:** registered so that a route with a literal segment wins over a parameter route at the same position (`/pets/search` before `/pets/:petId`), because Hono matches in registration order. Operations keep model order otherwise. The route count equals the number of operations.
  - **Template context** (documented in `templates/mock/README.md`, contract version 1): `package.json`: `nameLiteral`, `versionLiteral` (both JSON string literals from `Json.quote`); `server.ts`: `port` (3000); `routes.ts`: `routes` (each `methodLiteral`, `pathLiteral`, `idLiteral`, all `Json.quote`d); `validate.ts`: none; `Dockerfile`: `nodeImage`, `port`; `README.md`: `title`, `port`, `routes` (each `method`, `path`, `operationId`).

## Tasks

### Task 1: Emit the project, the example data and the request schemas

- [ ] **Step 1: Write the failing test**

`backend/generators/mock/src/test/java/dev/emitkit/gen/mock/MockServerGeneratorTest.java`. `ctx()` is `new GeneratorContext(".emitkit/", "1.2.3", new PackageNames(null, null, null, null, null), List.of(), Optional.empty())`; `file(files, path)` returns one file's content.

```java
class MockServerGeneratorTest {

  private final MockServerGenerator generator = new MockServerGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "polymorphism", "reserved-words"})
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test void outputIsByteStable() { /* same model, same files, same bytes */ }
  @Test void idIsMOCK() { assertThat(generator.id()).isEqualTo(GeneratorId.MOCK); }
  @Test void emitsTheNineFiles() { /* package.json, tsconfig.json, Dockerfile, README.md, src/{server,routes,validate}.ts, src/{examples,schemas}.json under .emitkit/mock/ */ }

  @Test void examplesJson_hasOneEntryPerOperation() { /* petstore: keys == the 3 operationIds */ }
  @Test void examplesJson_statusIsFirst2xxKey() {
    /* petstore createPet -> 201 with body null; getPetById -> 200 with {"id":1,"name":"string","tag":"string"}; listPets -> 200 with a one-item array */
  }
  @Test void examplesJson_prefersSpecExample() { /* a model whose 200 response has example Map.of("name","Rex") -> that body, not synthesized */ }
  @Test void examplesJson_status2XX_is200_andNoSuccessKey_is200() { /* keys "2XX" and "default" only */ }
  @Test void schemasJson_onlyJsonBodies() { /* petstore: createPet present with required true; listPets and getPetById absent; a multipart body op absent */ }
  @Test void routesTs_hasOneRoutePerOperation() { /* count of "app.on(" == model.operations().size() for petstore and big-200-ops */ }
  @Test void braceParamsBecomeColonParams() { /* "/pets/{petId}" -> "/pets/:petId" */ }
  @Test void literalSegmentRoute_isRegisteredBeforeParamRoute() { /* model with /pets/{id} listed before /pets/search: routes.ts has "/pets/search" first */ }
  @Test void specialCharactersInIdsAndPaths_areEscapedAsLiterals() { /* reserved-words: every routes.ts line is a valid JS string literal pair; operationId containing a quote is escaped */ }
  @Test void packageJson_pinsEveryDependencyExactly() { /* no ^, ~, latest or * in package.json; the six versions from Interfaces appear */ }
  @Test void tsconfig_resolvesJsonModules() { /* contains "resolveJsonModule": true and NodeNext */ }
}
```

`MockTemplateReadmeTest` (same shape as GEN-32's `everyTagUsedInABuiltInTemplateIsDocumented`, `readmeDeclaresTheGeneratorsContractVersion`, `everyBuiltInTemplateIsListed`, with `GENERATOR = "mock"` and `new MockServerGenerator().templateContractVersion()`).

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:mock:test`
Expected: the module does not exist yet, so the build fails with `Project 'generators:mock' not found`.

- [ ] **Step 3: Implement**

1. `settings.gradle.kts`: add `"generators:mock"` after `"generators:docs"`.
2. `generators/mock/build.gradle.kts`:

```kotlin
plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    testImplementation(testFixtures(project(":generators:core")))
    testImplementation(libs.jackson.databind) // tests read examples.json and schemas.json
}
```

3. `MockData` builds both JSON documents as `LinkedHashMap` trees in model order and writes them with `ExampleSynthesizer.toJson`. They are data, not Mustache templates (no JSON escaping in the template layer). Request schemas come from `new JsonSchemaRenderer(model.schemas()).render(body.schema(), null)`. A request body counts as JSON when its content type is `application/json` or ends with `+json`.
4. `MockRoutes` produces the ordered route list: stable sort of the operations by a key that puts a literal segment before a `{param}` segment at the first position where two paths differ; rewrite each `{name}` to `:name` with `\{([^}]+)}`. Every string that lands in TypeScript goes through `Json.quote`.
5. `MockServerGenerator.generate` builds `Templates.forGenerator("mock", ctx.templateOverrides())` once and renders the seven templates with the contexts in Interfaces. Output file names carry no `.mustache` suffix.
6. Template content, exactly (adjust only what `tsc --strict` rejects in Task 3):

`routes.ts.mustache`:

```ts
import type { Hono } from "hono";
import { respond } from "./validate.js";

export function registerRoutes(app: Hono): void {
{{#routes}}
  app.on({{{methodLiteral}}}, {{{pathLiteral}}}, (c) => respond(c, {{{idLiteral}}}));
{{/routes}}
}
```

`server.ts.mustache`:

```ts
import { Hono } from "hono";
import { serve } from "@hono/node-server";
import { registerRoutes } from "./routes.js";

const app = new Hono();
registerRoutes(app);
const port = Number(process.env.PORT ?? {{port}});
serve({ fetch: app.fetch, port });
console.log(`mock server listening on ${port}`);
```

`validate.ts.mustache` (the ajv import pattern is the one GEN-19's toolchain fixture compiles):

```ts
import type { Context } from "hono";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import AjvModule from "ajv";
import addFormatsModule from "ajv-formats";
import examples from "./examples.json" with { type: "json" };
import schemas from "./schemas.json" with { type: "json" };

const Ajv = AjvModule.default;
const ajv = new Ajv({ allErrors: true, strict: false, logger: false });
addFormatsModule.default(ajv);

const validators = new Map(
  Object.entries(schemas as unknown as Record<string, { required: boolean; schema: object }>).map(
    ([id, entry]) => [id, { required: entry.required, validate: ajv.compile(entry.schema) }] as const,
  ),
);
const table = examples as unknown as Record<string, { status: number; body: unknown }>;

export async function respond(c: Context, operationId: string): Promise<Response> {
  const check = validators.get(operationId);
  if (check) {
    const text = await c.req.text();
    let body: unknown;
    let parsed = true;
    if (text.length === 0) {
      parsed = !check.required;
    } else {
      try {
        body = JSON.parse(text);
      } catch {
        parsed = false;
      }
    }
    if (!parsed || (text.length > 0 && !check.validate(body))) {
      const errors = (check.validate.errors ?? []).map((e) => ({ path: e.instancePath, message: e.message }));
      return c.json(
        { type: "about:blank", title: "Bad Request", status: 400, errors: parsed ? errors : [{ path: "", message: "body is missing or not valid JSON" }] },
        400,
        { "Content-Type": "application/problem+json" },
      );
    }
  }
  const example = table[operationId] ?? { status: 200, body: null };
  const status = example.status as ContentfulStatusCode;
  if (example.body === null || status === 204 || status === 205) {
    return c.body(null, example.status as 204);
  }
  return c.json(example.body, status);
}
```

   `ajv.errors` from a previous run must not leak: read `check.validate.errors` only right after a failed `validate` call, as above. If `tsc` rejects a Hono status type, change the casts, not the behaviour.

7. Generate goldens with `-Dgolden.update=true`. Read every golden file before committing. The example values are the review surface.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:mock:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(mock): hono server project with examples, request schemas and routes"`

### Task 2: Register the generator

- [ ] **Step 1: Write the failing test**

Add to the existing registry test class under `backend/worker-app/src/test/java/dev/emitkit/worker/steps/` (find it with `grep -rl GeneratorRegistry backend/worker-app/src/test`):

```java
@Test void mockGeneratorIsRegistered() {
  assertThat(new GeneratorRegistry().require(GeneratorId.MOCK)).isInstanceOf(MockServerGenerator.class);
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :worker-app:test --tests '*GeneratorRegistry*'`
Expected: FAIL with `GENERATOR_ERROR` (`require` is CFG-01's), or a compile error before the dependency is added.

- [ ] **Step 3: Implement**

Add `implementation(project(":generators:mock"))` to `worker-app/build.gradle.kts` and `new MockServerGenerator()` to the list in `GeneratorRegistry`. Other GEN tickets add their lines in the same two places: keep your change to one line each.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :worker-app:test --tests '*GeneratorRegistry*'`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(mock): register the mock server generator"`

### Task 3: Compile and boot the generated server in the toolchain image, offline

The toolchain image has `node`, `tsc`, `hono`, `@hono/node-server`, `ajv` and `ajv-formats` (GEN-19) and no network, so this test needs no npm install and runs in CI like `CompileAllFixturesIT`. It is not opt-in: it skips only when the image is missing, and fails when `-Dcompile-tests.required=true` (the `Toolchain` workflow sets it).

- [ ] **Step 1: Write the failing test**

`backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/MockServerSmokeIT.java`, with the same `@BeforeAll requireToolchain()` as `CompileAllFixturesIT` (copy its body). The image is the one `ToolchainContainer` uses (`emitkit.toolchain.image`, default `emitkit/toolchain:test`).

```java
@ParameterizedTest @MethodSource("fixtures")   // FixtureSpecs.ALL
void generatedMockServerPassesTsc(String fixture) {
  var report = toolchain.check(files(fixture), Set.of("typescript"));
  assertThat(report.results()).isNotEmpty();
  assertThat(report.results()).allSatisfy(r -> assertThat(r.exitCode()).as(r.tool() + "\n" + r.output()).isZero());
}

@Test void petstore_validBodyGets2xx_invalidBodyGets400_unknownRouteGets404() {
  var result = toolchain.runScript(files("petstore"), Map.of("smoke.mjs", smokeScript()),
      "cd /work/.emitkit/mock && tsc -p . && (PORT=3100 node dist/server.js > /work/server.log 2>&1 & echo $! > /work/pid) "
      + "&& node /work/smoke.mjs; rc=$?; kill $(cat /work/pid) 2>/dev/null; cat /work/server.log >&2; exit $rc");
  assertThat(result.exitCode()).as(result.output()).isZero();
  var out = JsonMapper.builder().build().readTree(result.stdoutLastLine()).get("results");  // [{name, status, contentType, body}]; tools.jackson.databind.json.JsonMapper
  assertThat(out).containsExactly(
      /* GET /pets            -> 200, application/json, [{"id":1,"name":"string","tag":"string"}] */
      /* GET /pets/7          -> 200, application/json, {"id":1,"name":"string","tag":"string"} */
      /* POST /pets {"id":1,"name":"Rex"} -> 201, no body */
      /* POST /pets {"name":5}            -> 400, application/problem+json, errors non-empty */
      /* POST /pets not-json              -> 400, application/problem+json */
      /* POST /pets (empty body)          -> 400 (the body is required) */
      /* GET /nope            -> 404 */);
}
```

`files(fixture)` is `new MockServerGenerator().generate(FixtureSpecs.load(fixture), ctx())` with the compile-tests `ctx()` and `outputDir` `.emitkit/`. `smoke.mjs` (test resource `mock/smoke.mjs`) waits for `http://127.0.0.1:3100/pets` to answer (retry every 100 ms, up to 10 s), runs the seven requests with `fetch`, and prints one JSON line `{"results":[...]}` to stdout. Loopback works with `--network none`.

`ToolchainContainer.runScript(List<GeneratedFile> files, Map<String, String> extraFiles, String shellScript)` returns `record ScriptResult(int exitCode, String output, String stdoutLastLine)`. It does what `checkIn` does for the directory, the `-v dir:/work`, `--network none --read-only --user 10001` and `cleanup(dir)`, but writes each file straight to `dir/<path>` (plus `extraFiles` at `dir/<name>`) instead of a tar, and runs `docker run ... --entrypoint sh <image> -c <script>` with the same 180 s timeout.

- [ ] **Step 2: Run it — expect FAIL**

Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && cd backend && ./gradlew :generators:compile-tests:test --tests 'dev.emitkit.gen.compile.MockServerSmokeIT' -Dcompile-tests.required=true`
Expected: FAIL: `runScript` does not exist, then (once it does) any template mistake shows as a `tsc` error or a wrong status.

- [ ] **Step 3: Implement**

Add `runScript`, add `testImplementation(project(":generators:mock"))` to the module's `build.gradle.kts`, and fix the templates until both tests pass. The module's `emitkit.toolchain.image` system property already reaches the test JVM. The `kill` in the script runs even when a request fails, so no stray process outlives the container.

- [ ] **Step 4: Run it — expect PASS**

Run: the Step 2 command.
Expected: PASS: every fixture compiles under `tsc --strict`, and the smoke run reports the seven results above. Re-run `./gradlew :generators:mock:test` to confirm the goldens still match.

- [ ] **Step 5: Commit**: `git commit -m "test(mock): compile and boot the generated server in the toolchain image"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-23`.
- [ ] CI is green, including the `Toolchain` workflow (which runs `MockServerSmokeIT` offline), `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `OUTPUT_MOCK` and on when the flag is on (the flag check itself lives in CFG-01).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the file tree under `mock/`, the example selection rule, the 400 response shape, and `MockServerGenerator` (`GeneratorId.MOCK`).

## Notes for the implementer

- `examples.json` and `schemas.json` are data files, not templates. Do not render them through Mustache.
- Do not copy `JsonSchemaRenderer`, `Json` or `ExampleSynthesizer`: they are in core (GEN-21). If they are missing, GEN-21 has not merged: stop and report.
- The user's own `npm install` (Dockerfile, README) uses the registry; only the smoke test is offline, because it runs on the pre-installed modules in the image.
- Other GEN tickets also touch `GeneratorRegistry`, `worker-app/build.gradle.kts` and `compile-tests/build.gradle.kts`. Keep the edits to one added line each so merges are trivial.
