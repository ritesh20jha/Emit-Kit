# GEN-24 · React Query hooks generator

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `ReactQueryGenerator` emits a `@tanstack/react-query` package on top of the generated TypeScript SDK: `use{Op}Query` for GET, `use{Op}Mutation` for other methods, a query-key factory per tag, and invalidation helpers. The package type-checks with `tsc --strict` in the toolchain.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-24`

**Spec:** v2 §6.2 (React Query row) · **Flag:** `OUTPUT_REACT_QUERY` (enforced by CFG-01's config validation, which also requires the TypeScript SDK; this ticket adds no second check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/react-query/build.gradle.kts` (depends on `:generators:typescript-sdk`, see Notes)
- Create: `backend/generators/react-query/src/main/java/dev/emitkit/gen/reactquery/ReactQueryGenerator.java`
- Create: `backend/generators/react-query/src/main/java/dev/emitkit/gen/reactquery/HookView.java` (one view per tag and operation)
- Create: `backend/generators/react-query/src/main/java/dev/emitkit/gen/reactquery/package-info.java`
- Create: `backend/generators/react-query/src/main/resources/templates/react-query/` (`package.json.mustache`, `tsconfig.json.mustache`, `keys.ts.mustache`, `hooks.ts.mustache`, `index.ts.mustache`, `README.md.mustache`, and `README.md` in GEN-30 format)
- Create: `backend/generators/react-query/src/test/java/dev/emitkit/gen/reactquery/ReactQueryGeneratorTest.java`
- Create: `backend/generators/react-query/src/test/resources/golden/` (goldens; excluded from PR size)
- Modify: `backend/generators/typescript-sdk/src/main/java/dev/emitkit/gen/typescriptsdk/` (add `public final class TypeScriptSdkNames`, a facade over the package-private `TsNames`)
- Create: `backend/generators/typescript-sdk/src/test/java/dev/emitkit/gen/typescriptsdk/TypeScriptSdkNamesTest.java`
- Create: `backend/compile-tests/src/test/java/dev/emitkit/gen/compile/ReactQueryCompileIT.java` (in the existing compile-tests module)
- Modify: `backend/settings.gradle.kts` (include `generators:react-query`)
- Modify: `backend/worker-app/build.gradle.kts`, `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (register `new ReactQueryGenerator()`)

## Interfaces

- **Consumes:**
  - `Generator`, `GeneratorContext`, `GeneratedFile`, `FileKind`, `GeneratorId.REACT_QUERY` (CFG-01).
  - `PackageNames.npmScope`, `npmName` (core).
  - `TypeScriptSdkNames` (this ticket, typescript-sdk): `clientClass(ApiModel)`, `resourceMember(String tag)`, `methodName(String operationId)`, `sdkPackageName(PackageNames)`, `resourceFile(String tag)`.
  - `TemplateResolver` (GEN-30).
  - `FixtureSpecs`, `GoldenFiles` (core testFixtures).
- **Produces:**
  - `ReactQueryGenerator implements Generator`, id `GeneratorId.REACT_QUERY`.
  - `TypeScriptSdkNames`, a public facade with the four static methods above. It returns exactly the names `TsNames` and `TsClientView` use, so the hooks call the methods the SDK exports.
  - Files under `{outputDir}sdk/typescript-react-query/` (`FileKind.GENERATED`):

| Path | Content |
|---|---|
| `package.json` | Name `<scope>/<npmName>-react-query` (or `<npmName>-react-query` with no scope). Version `ctx.version()`. `"type": "module"`. Dependencies: `@tanstack/react-query` (exact pinned version) and the SDK package at `ctx.version()`. Peer dependency: `react` `>=18`. |
| `tsconfig.json` | NodeNext, strict, `outDir: dist`, `rootDir: src`. |
| `src/keys.ts` | One key factory per tag. |
| `src/hooks/<tag-file>.ts` | Hooks per operation in that tag. |
| `src/index.ts` | Re-exports every `keys` and `hooks` file. |
| `README.md` | Install line and one example. |

  - Hook signatures. `{Client}` is `TypeScriptSdkNames.clientClass(model)`. `M` is `{Client}["{member}"]["{method}"]`.
    - GET: `export function use{Op}Query(client: {Client}, args: Parameters<M>, options?: Omit<UseQueryOptions<Awaited<ReturnType<M>>>, "queryKey" | "queryFn">)`. It calls `useQuery({ queryKey: {tag}Keys.{op}(args), queryFn: () => client.{member}.{method}(...args), ...options })`.
    - Other methods: `export function use{Op}Mutation(client: {Client}, options?: Omit<UseMutationOptions<Awaited<ReturnType<M>>, unknown, Parameters<M>>, "mutationFn">)`. It calls `useMutation({ mutationFn: (args: Parameters<M>) => client.{member}.{method}(...args), ...options })`.
    - `{Op}` is the PascalCase form of the method name (`TypeScriptSdkNames.methodName` then capitalised).
  - Key factory, per tag `{tag}`: `export const {tag}Keys = { all: ["{tagName}"] as const, {op}: (args: Parameters<M>) => ["{tagName}", "{method}", args] as const }`. `{tag}` is the camel-case resource name.
  - Invalidation helper, per tag: `export function invalidate{Tag}(queryClient: QueryClient): Promise<void>` calling `queryClient.invalidateQueries({ queryKey: {tag}Keys.all })`.
  - Goldens for `petstore`, `multi-tag`, `auth-schemes`.

## Tasks

### Task 1: Expose the TypeScript SDK names

- [ ] **Step 1: Write the failing test**

`backend/generators/typescript-sdk/src/test/java/dev/emitkit/gen/typescriptsdk/TypeScriptSdkNamesTest.java`:

```java
class TypeScriptSdkNamesTest {

  @Test void clientClass_isTheSameNameTheSdkExports() {
    var model = FixtureSpecs.load("petstore");
    var sdk = new TypeScriptSdkGenerator().generate(model, ctx());
    var client = sdk.stream().filter(f -> f.path().endsWith("src/client.ts")).findFirst().orElseThrow().content();
    assertThat(client).contains("export class " + TypeScriptSdkNames.clientClass(model) + " ");
  }
  @Test void methodName_matchesTheResourceMethod() {
    var model = FixtureSpecs.load("petstore");
    var op = model.operations().getFirst();
    assertThat(TypeScriptSdkNames.methodName(op.operationId())).isEqualTo(TsNames.methodName(op.operationId()));
  }
  @Test void resourceMember_matchesTheClientProperty() { /* e.g. "pets" for tag pets */ }
  @Test void sdkPackageName_scopedAndUnscoped() {
    assertThat(TypeScriptSdkNames.sdkPackageName(new PackageNames("acme", "petstore-sdk", null, null, null))).isEqualTo("@acme/petstore-sdk");
    assertThat(TypeScriptSdkNames.sdkPackageName(new PackageNames(null, "petstore-sdk", null, null, null))).isEqualTo("petstore-sdk");
  }
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:typescript-sdk:test --tests 'dev.emitkit.gen.typescriptsdk.TypeScriptSdkNamesTest'`
Expected: compile error, `TypeScriptSdkNames` does not exist.

- [ ] **Step 3: Implement**

`TypeScriptSdkNames` is `public final class` in `dev.emitkit.gen.typescriptsdk`. Each static method delegates to `TsNames` (package-private, unchanged). `clientClass(model)` uses the same computation as `TsClientView.className` (the name the SDK's `client.ts` exports, with the `Client` suffix once). `sdkPackageName` returns `"@" + scope + "/" + npmName` when `npmScope` is non-null, else `npmName`. Do not change `TsNames`, `TsClientView` or any golden. The SDK output must stay byte-identical.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:typescript-sdk:test`
Expected: PASS, and the existing TypeScript SDK goldens are unchanged.

- [ ] **Step 5: Commit**: `git commit -m "feat(ts-sdk): public names facade for dependent generators"`

### Task 2: Module, keys and hooks with goldens

- [ ] **Step 1: Write the failing test**

`backend/generators/react-query/src/test/java/dev/emitkit/gen/reactquery/ReactQueryGeneratorTest.java`:

```java
class ReactQueryGeneratorTest {

  private final ReactQueryGenerator generator = new ReactQueryGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "multi-tag", "auth-schemes"})
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test void outputIsByteStable() { /* same model, same bytes */ }
  @Test void idIsREACT_QUERY() { assertThat(generator.id()).isEqualTo(GeneratorId.REACT_QUERY); }
  @Test void getOperation_becomesUseQuery() { /* petstore listPets -> export function useListPetsQuery */ }
  @Test void postOperation_becomesUseMutation() { /* createPet -> export function useCreatePetMutation */ }
  @Test void keysFactory_onePerTag_withAllKey() { /* export const petsKeys = { all: ["pets"] as const, ... } */ }
  @Test void invalidateHelper_perTag() { /* export function invalidatePets(queryClient: QueryClient) */ }
  @Test void packageJson_dependsOnSdkAtSameVersion() { /* "<sdk>": ctx.version() */ }
  @Test void packageJson_pinsReactQueryExactly() { /* no ^ or ~ */ }
  @Test void noSdk_inputStillEmitsValidFile() { /* a model with no operations emits keys/index only */ }
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:react-query:test`
Expected: FAIL, the module does not exist yet (`Project 'generators:react-query' not found`).

- [ ] **Step 3: Implement**

1. `settings.gradle.kts`: add `"generators:react-query"`.
2. `build.gradle.kts`:

```kotlin
plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    api(project(":generators:typescript-sdk"))
    testImplementation(testFixtures(project(":generators:core")))
}
```

3. `ReactQueryGenerator`: group operations by tag (declared order first, then first-seen, as `DocsGenerator.groups`). For each group, build a `HookView` with the names from `TypeScriptSdkNames`. Render `keys.ts` and `hooks/<file>.ts` per group through `TemplateResolver`. Render `package.json`, `tsconfig.json`, `index.ts` and `README.md` with a view holding `clientClass`, `sdkPackage`, `version`, `reactQueryVersion` (pinned constant in the generator, a version at least two weeks old at implementation time), `tags`.
4. Goldens with `-Dgolden.update=true`. Read every golden file before committing.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:react-query:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(react-query): keys, query and mutation hooks with goldens"`

### Task 3: Type-check the package in the toolchain and register the generator

- [ ] **Step 1: Write the failing test**

`backend/compile-tests/src/test/java/dev/emitkit/gen/compile/ReactQueryCompileIT.java`. It runs the TypeScript SDK and the React Query generator for each fixture, then checks them with `ToolchainContainer` (`languages = {typescript}`). It follows the same skip rules as `CompileAllFixturesIT`.

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "multi-tag", "auth-schemes"})
void reactQueryPackageTypeChecks(String fixture) {
  var model = FixtureSpecs.load(fixture);
  var files = new ArrayList<>(new TypeScriptSdkGenerator().generate(model, ctx()));  // keeps sdk/typescript/tsconfig.json
  var rq = new ReactQueryGenerator().generate(model, ctx()).stream()
      .filter(f -> !f.path().endsWith("tsconfig.json")).toList();
  files.addAll(rq);
  files.add(new GeneratedFile("sdk/typescript-react-query/tsconfig.json", OVERLAY_TSCONFIG, FileKind.GENERATED));
  files.addAll(TANSTACK_SHIMS);
  var report = toolchain.check(files, Set.of("typescript"));
  assertThat(report.results()).allSatisfy(r -> assertThat(r.exitCode()).as(r.tool() + " " + r.dir() + "\n" + r.output()).isZero());
}
```

`OVERLAY_TSCONFIG` is the test-only tsconfig for the React Query directory. It maps the SDK package to the SDK source and includes the shim directory:

```json
{ "compilerOptions": { "target": "ES2022", "module": "NodeNext", "moduleResolution": "NodeNext", "strict": true, "noEmit": true, "baseUrl": ".", "paths": { "<SDK_PACKAGE>": ["../typescript/src/index.ts"] } }, "include": ["src", "shims"] }
```

Replace `<SDK_PACKAGE>` with `TypeScriptSdkNames.sdkPackageName(ctx().names())`.

`TANSTACK_SHIMS` is a list of two `GeneratedFile`s with `FileKind.GENERATED` under `sdk/typescript-react-query/shims/tanstack.d.ts`. It declares only what the hooks import: `useQuery`, `useMutation`, `UseQueryOptions`, `UseMutationOptions`, `QueryClient` (with `invalidateQueries`), typed loosely with `any`.

- [ ] **Step 2: Run it — expect FAIL**

Run: `docker build -t emitkit/toolchain:test deploy/docker/toolchain && cd backend && ./gradlew :generators:compile-tests:test --tests 'dev.emitkit.gen.compile.ReactQueryCompileIT' -Dcompile-tests.required=true`
Expected: FAIL until the hook signatures type-check. The first failure is usually a `Parameters<M>` spread that TypeScript rejects for a method with no parameters.

- [ ] **Step 3: Implement**

Fix the generated hooks until `tsc --noEmit --strict` passes on all three fixtures. Do not weaken the overlay. Do not add `// @ts-nocheck`. If the spread for zero-parameter methods fails, use `(client.x.y as (...a: Parameters<M>) => ReturnType<M>)(...args)` only in that case, and cover it with a fixture in the golden.

Wire the generator: add `implementation(project(":generators:react-query"))` to `worker-app/build.gradle.kts`, and `new ReactQueryGenerator()` to `GeneratorRegistry`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:compile-tests:test --tests 'dev.emitkit.gen.compile.ReactQueryCompileIT' -Dcompile-tests.required=true && ./gradlew :worker-app:test --tests '*GeneratorRegistry*'`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "test(react-query): type-check the hooks in the toolchain image"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-24`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The TypeScript SDK goldens are unchanged.
- [ ] The feature is off by default behind `OUTPUT_REACT_QUERY` and on when the flag is on (the flag check itself lives in CFG-01).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: `ReactQueryGenerator` (`GeneratorId.REACT_QUERY`), the hook and key signatures above, and `TypeScriptSdkNames`.

## Notes for the implementer

- The Depends line above is the brief's. This ticket also needs `:generators:typescript-sdk` as a Gradle module dependency (for `TypeScriptSdkNames`). That dependency is not in the brief, and the wave table does not list it. Report it. The TypeScript SDK is already merged in v1, so the module dependency does not add an ordering constraint.
- The shim approach is deliberate. The toolchain has no `@tanstack/react-query` types, and a real install is not allowed (`--network none`). The shim is test-only. It is never shipped in generated output.
