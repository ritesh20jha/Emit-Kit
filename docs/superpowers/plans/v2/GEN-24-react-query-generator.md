# GEN-24 · React Query hooks generator

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `ReactQueryGenerator` emits a `@tanstack/react-query` package on top of the generated TypeScript SDK, using the exact class, resource and method names the SDK exports: `use{Op}Query` for GET, `use{Op}Mutation` for other methods, a query-key factory per tag, and invalidation helpers. The package type-checks with `tsc --strict` in the toolchain.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-24`

**Spec:** v2 §6.2 (React Query row) · **Flag:** `OUTPUT_REACT_QUERY` (enforced by CFG-01's config validation, which also requires the TypeScript SDK; this ticket adds no second check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/react-query/build.gradle.kts` (depends on `:generators:typescript-sdk`, see Notes)
- Create: `backend/generators/react-query/src/main/java/dev/emitkit/gen/reactquery/ReactQueryGenerator.java`
- Create: `backend/generators/react-query/src/main/java/dev/emitkit/gen/reactquery/package-info.java`
- Create: `backend/generators/react-query/src/main/resources/templates/react-query/` (`package.json.mustache`, `tsconfig.json.mustache`, `keys.ts.mustache`, `hooks.ts.mustache`, `index.ts.mustache`, `README.md.mustache`, and `README.md` in GEN-30 format)
- Create: `backend/generators/react-query/src/test/java/dev/emitkit/gen/reactquery/ReactQueryGeneratorTest.java`, `ReactQueryTemplateReadmeTest.java`
- Create: `backend/generators/react-query/src/test/resources/golden/` (goldens; excluded from PR size)
- Create: `backend/generators/typescript-sdk/src/main/java/dev/emitkit/gen/typescriptsdk/TypeScriptSdkNames.java` (public facade; see Interfaces)
- Modify: `backend/generators/typescript-sdk/src/main/java/dev/emitkit/gen/typescriptsdk/TsResources.java` (extract the per-group method-name loop into `static List<String> methodNames(Group)`; `render` calls it; output unchanged)
- Create: `backend/generators/typescript-sdk/src/test/java/dev/emitkit/gen/typescriptsdk/TypeScriptSdkNamesTest.java`
- Create: `backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/ReactQueryCompileIT.java` (in the existing compile-tests module)
- Modify: `backend/generators/compile-tests/build.gradle.kts` (add `testImplementation(project(":generators:react-query"))`, `":generators:typescript-sdk"` is already there)
- Modify: `backend/settings.gradle.kts` (include `generators:react-query`)
- Modify: `backend/worker-app/build.gradle.kts`, `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (register `new ReactQueryGenerator()`; one added line each)

## Interfaces

- **Consumes:**
  - `Generator`, `GeneratorContext`, `GeneratedFile`, `FileKind`, `GeneratorId.REACT_QUERY` (CFG-01); `PackageNames.npmScope`, `npmName` (core).
  - From GEN-30: `Templates.forGenerator("react-query", ctx.templateOverrides())` and `render(template, context)` (override first, then built-in). `REACT_QUERY` derives the template folder `react-query` through the SPI default `templateName()`. `TemplateReadme` (core testFixtures).
  - The real TypeScript SDK (v1, `generators/typescript-sdk`): the class `{Title}Client` (`TsClientView.className`) exported from `src/client.ts`, one `readonly {member}: {Tag}Resource` property per resource, and `async {method}(...)` per operation in `src/resources/{file}.ts`. Resources and method names come from `TsResources.groups(model)` (tags whose resource class names are equal after lower-casing merge into one resource; the client member gets a `_` suffix when it would shadow a client member) and from `unique(TsNames.methodName(operationId), used)` per resource (a second name gets `2`, `3`, ...). The hooks must use these exact results, so they are exposed, not recomputed.
  - `FixtureSpecs`, `GoldenFiles` (core testFixtures).
- **Produces:**
  - `ReactQueryGenerator implements Generator`, id `GeneratorId.REACT_QUERY`.
  - `public final class TypeScriptSdkNames` in `dev.emitkit.gen.typescriptsdk`, a facade over the package-private SDK classes. It returns what the SDK generator itself uses:

```java
public static String clientClass(ApiModel model);              // TsClientView.className(model), e.g. "PetstoreClient"
public static String sdkPackageName(PackageNames names);       // "@scope/npmName", or "npmName" when npmScope is null or empty (as TsClientView.of)
public static List<SdkResource> resources(ApiModel model);     // TsResources.groups(model) in order, each with its method names
public static String literal(String value);                    // TsClientView.quote: a TypeScript string literal
public record SdkResource(String file, String member, List<String> tags, List<SdkMethod> methods) {}
public record SdkMethod(Operation operation, String name) {}   // name = the method name the SDK resource class declares
```

    `member` is `TsResources.clientMember(...)` as in `Group.member()`; `tags` is the group's tag list in model order; `methods` follow `Group.operations()` with names from `TsResources.methodNames(group)`.
  - Files under `{outputDir}sdk/typescript-react-query/` (`FileKind.GENERATED`; root normalised like the SDK's `sdkRoot`):

| Path | Content |
|---|---|
| `package.json` | Name `<scope>/<npmName>-react-query` (or `<npmName>-react-query` with no scope). Version `ctx.version()`. `"type": "module"`. Dependencies: `@tanstack/react-query` `5.62.7` (exact; verify it exists on npm, else use the nearest older patch) and the SDK package at `ctx.version()`. Peer dependency: `react` `>=18`. Dev dependency: `typescript` `5.9.3`. |
| `tsconfig.json` | NodeNext, strict, `outDir: dist`, `rootDir: src`, `include: ["src"]`. |
| `src/keys.ts` | One key factory per SDK resource. |
| `src/hooks/<file>.ts` | Hooks and the invalidation helper of that resource (`<file>` = `SdkResource.file()`). |
| `src/index.ts` | `export * from "./keys.js";` then one `export * from "./hooks/<file>.js";` per resource. |
| `README.md` | Install line and one example. |

  - Hook shapes. `C` is `clientClass(model)`; `M` is `C["{member}"]["{name}"]` (a TypeScript indexed access type, written out in full in each place).
    - GET: `export function use{Op}Query(client: C, args: Parameters<M>, options?: Omit<UseQueryOptions<Awaited<ReturnType<M>>>, "queryKey" | "queryFn">)` returning `useQuery({ queryKey: {member}Keys.{name}(args), queryFn: () => client.{member}.{name}(...args), ...options })`.
    - Every other method (the HTTP method is not `GET`): `export function use{Op}Mutation(client: C, options?: Omit<UseMutationOptions<Awaited<ReturnType<M>>, unknown, Parameters<M>>, "mutationFn">)` returning `useMutation({ mutationFn: (args: Parameters<M>) => client.{member}.{name}(...args), ...options })`.
    - `{Op}` is `name` with its first letter upper-cased. If two hooks in the whole package would get the same function name (names are unique per resource only), the later one gets `2`, `3`, ... appended to `{Op}`.
  - Key factory per resource: `export const {member}Keys = { all: [<first tag as literal>] as const, {name}: (args: Parameters<M>) => [<first tag literal>, <name literal>, args] as const, ... }`. All strings go through `literal`.
  - Invalidation helper per resource, in the hooks file: `export function invalidate{Member}(queryClient: QueryClient): Promise<void>` returning `queryClient.invalidateQueries({ queryKey: {member}Keys.all })` (`{Member}` is `member` with its first letter upper-cased).
  - Template contexts (documented in `templates/react-query/README.md`, contract version 1): `package.json`: `nameLiteral`, `versionLiteral`, `sdkPackageLiteral`, `reactQueryVersionLiteral`; `keys.ts` and `hooks.ts`: `clientClass`, `sdkPackageLiteral`, `resources` / the one resource with `member`, `memberLiteral`, `memberPascal`, `tagLiteral`, `methods` (each `name`, `nameLiteral`, `hookName`, `isQuery`); `hooks.ts` also `hasQueries`, `hasMutations`; `index.ts`: `files`; `README.md`: `packageName`, `sdkPackage`.
  - Goldens for `petstore`, `multi-tag`, `auth-schemes`.

## Tasks

### Task 1: Expose the TypeScript SDK names

- [ ] **Step 1: Write the failing test**

`backend/generators/typescript-sdk/src/test/java/dev/emitkit/gen/typescriptsdk/TypeScriptSdkNamesTest.java`. `ctx()` is `new GeneratorContext(".emitkit/", "1.2.3", new PackageNames("acme", "petstore-sdk", null, null, null), List.of("typescript"), Optional.empty())`.

```java
class TypeScriptSdkNamesTest {

  @Test void clientClass_isTheNameTheSdkExports() {
    var model = FixtureSpecs.load("petstore");
    var client = content(new TypeScriptSdkGenerator().generate(model, ctx()), "sdk/typescript/src/client.ts");
    assertThat(client).contains("export class " + TypeScriptSdkNames.clientClass(model) + " ");
  }

  @ParameterizedTest @ValueSource(strings = {"petstore", "multi-tag", "reserved-words", "no-operation-ids", "bookshelf", "enums"})
  void resourcesAndMethods_matchTheGeneratedSdk(String fixture) {
    var model = FixtureSpecs.load(fixture);
    var files = new TypeScriptSdkGenerator().generate(model, ctx());
    var client = content(files, "sdk/typescript/src/client.ts");
    var resources = TypeScriptSdkNames.resources(model);
    assertThat(resources).isNotEmpty();
    for (var resource : resources) {
      assertThat(client).contains("readonly " + resource.member() + ": ");
      var file = content(files, "sdk/typescript/src/resources/" + resource.file() + ".ts");
      for (var method : resource.methods()) {
        assertThat(file).contains("  async " + method.name() + "(");
      }
    }
    // every operation appears exactly once
    assertThat(resources.stream().flatMap(r -> r.methods().stream()).count()).isEqualTo(model.operations().size());
  }

  @Test void sameResourceTags_shareOneEntry() { /* a model with tags "Pets" and "pets": one SdkResource whose tags() holds both */ }
  @Test void duplicateMethodNames_getNumericSuffix_likeTheSdk() { /* two operationIds in one tag that map to the same member name -> name and name2 */ }
  @Test void sdkPackageName_scopedAndUnscopedAndEmptyScope() {
    assertThat(TypeScriptSdkNames.sdkPackageName(new PackageNames("acme", "petstore-sdk", null, null, null))).isEqualTo("@acme/petstore-sdk");
    assertThat(TypeScriptSdkNames.sdkPackageName(new PackageNames(null, "petstore-sdk", null, null, null))).isEqualTo("petstore-sdk");
    assertThat(TypeScriptSdkNames.sdkPackageName(new PackageNames("", "petstore-sdk", null, null, null))).isEqualTo("petstore-sdk");
  }
  @Test void literal_escapesQuotesAndLineSeparators() { assertThat(TypeScriptSdkNames.literal("a\"b\u2028")).isEqualTo("\"a\\\"b\\u2028\""); }
}
```

(`content(files, suffix)` finds the file whose path ends with the suffix. `PackageNames` has the five-argument constructor from v1; CFG-01 keeps it.)

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:typescript-sdk:test --tests 'dev.emitkit.gen.typescriptsdk.TypeScriptSdkNamesTest'`
Expected: compile error, `TypeScriptSdkNames` does not exist.

- [ ] **Step 3: Implement**

1. In `TsResources`, extract the loop from `render` (`unique(TsNames.methodName(op.operationId()), used)` over `group.operations()`) into `static List<String> methodNames(Group group)`; `render` calls it and zips the names with the operations. Nothing else changes.
2. `TypeScriptSdkNames` (`public final class`, private constructor, package `dev.emitkit.gen.typescriptsdk`): `clientClass` delegates to `TsClientView.className`; `resources` maps `TsResources.groups(model)` and pairs each operation with `methodNames`. `Group.tags()` is a comma-joined string for the doc comment and tag names may contain commas, so add a `List<String> tagList` component to `Group` (set from the same `entry.getValue()` list in `groups`; `groups` is the only place that builds one) and read that; `literal` delegates to `TsClientView.quote`; `sdkPackageName` follows `TsClientView.of`.
3. Do not change `TsNames`, the templates or any golden. The SDK output must stay byte-identical.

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
  @Test void hooksUseTheSdksOwnNames() {
    /* for every fixture in {petstore, multi-tag, reserved-words, bookshelf}: every hook body calls client.<member>.<name>(...args) with the member and name from TypeScriptSdkNames.resources */ }
  @Test void keysFactory_onePerResource_withAllKey() { /* export const petsKeys = { all: ["pets"] as const, listPets: (args: Parameters<PetstoreClient["pets"]["listPets"]>) => ["pets", "listPets", args] as const } */ }
  @Test void invalidateHelper_perResource() { /* export function invalidatePets(queryClient: QueryClient) */ }
  @Test void duplicateHookNames_getNumericSuffix() { /* two resources whose methods both capitalise to the same Op: useXQuery and useX2Query */ }
  @Test void tagAndOperationNamesWithQuotes_areEscapedAsLiterals() { /* a tag named a"b -> ["a\"b"] in keys.ts */ }
  @Test void indexReExportsEveryFile() { /* keys.js plus one hooks/<file>.js per resource */ }
  @Test void packageJson_dependsOnSdkAtSameVersion() { /* "<sdk>": ctx.version() */ }
  @Test void packageJson_pinsReactQueryExactly() { /* no ^ or ~ */ }
  @Test void modelWithNoOperations_emitsPackageFilesAndAnEmptyIndex() { /* no keys entries, no hooks files, index.ts still valid */ }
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

3. `ReactQueryGenerator`: build `Templates.forGenerator("react-query", ctx.templateOverrides())` once. Take `TypeScriptSdkNames.resources(model)`; do not group tags or derive method names again. For each resource, render `hooks.ts` into `src/hooks/<file>.ts`; render `keys.ts` once with all resources, then `package.json`, `tsconfig.json`, `index.ts` and `README.md`, with the contexts in Interfaces (strings through `TypeScriptSdkNames.literal`). The `@tanstack/react-query` version is a constant in the generator (`5.62.7`).
4. Goldens with `-Dgolden.update=true`. Read every golden file before committing.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:react-query:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(react-query): keys, query and mutation hooks with goldens"`

### Task 3: Type-check the package in the toolchain and register the generator

- [ ] **Step 1: Write the failing test**

`backend/generators/compile-tests/src/test/java/dev/emitkit/gen/compile/ReactQueryCompileIT.java`. It runs the TypeScript SDK and the React Query generator for each fixture, then checks them with `ToolchainContainer` (`languages = {typescript}`). It follows the same skip rules as `CompileAllFixturesIT`.

```java
@ParameterizedTest @ValueSource(strings = {"petstore", "multi-tag", "auth-schemes", "reserved-words", "bookshelf"})
void reactQueryPackageTypeChecks(String fixture) {
  var model = FixtureSpecs.load(fixture);
  var files = new ArrayList<>(new TypeScriptSdkGenerator().generate(model, ctx()));  // keeps sdk/typescript/tsconfig.json
  var rq = new ReactQueryGenerator().generate(model, ctx()).stream()
      .filter(f -> !f.path().endsWith("tsconfig.json")).toList();
  files.addAll(rq);
  files.add(new GeneratedFile("sdk/typescript-react-query/tsconfig.json", OVERLAY_TSCONFIG, FileKind.GENERATED));
  files.add(TANSTACK_SHIM);
  var report = toolchain.check(files, Set.of("typescript"));
  assertThat(report.results()).allSatisfy(r -> assertThat(r.exitCode()).as(r.tool() + " " + r.dir() + "\n" + r.output()).isZero());
}
```

`OVERLAY_TSCONFIG` is the test-only tsconfig for the React Query directory. It maps the SDK package to the SDK source and includes the shim directory:

```json
{ "compilerOptions": { "target": "ES2022", "module": "NodeNext", "moduleResolution": "NodeNext", "strict": true, "noEmit": true, "skipLibCheck": true, "paths": { "<SDK_PACKAGE>": ["../typescript/src/index.ts"] } }, "include": ["src", "shims"] }
```

Replace `<SDK_PACKAGE>` with `TypeScriptSdkNames.sdkPackageName(ctx().names())`.

`TANSTACK_SHIM` is one `GeneratedFile` (`FileKind.GENERATED`) at `sdk/typescript-react-query/shims/tanstack.d.ts`, a `declare module "@tanstack/react-query"` block with only what the hooks import. It follows the v5 shapes closely enough that a wrong call is an error: `useQuery<TData>(options: UseQueryOptions<TData> & { queryKey: readonly unknown[]; queryFn: () => Promise<TData> })`, `useMutation<TData, TError, TVars>(options: UseMutationOptions<TData, TError, TVars> & { mutationFn: (vars: TVars) => Promise<TData> })`, `UseQueryOptions<TData = unknown>` and `UseMutationOptions<TData = unknown, TError = unknown, TVars = void>` as object types with optional fields, and `class QueryClient { invalidateQueries(filters?: { queryKey?: readonly unknown[] }): Promise<void> }`. The overlay maps the SDK package to the SDK source, so the hooks are checked against the real generated SDK types.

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

- The Depends line above is the brief's. This ticket also needs `:generators:typescript-sdk` as a Gradle module dependency (for `TypeScriptSdkNames`). That dependency is not in the brief, and the wave table does not list it. Report it. The TypeScript SDK is already merged in v1, so the module dependency does not add an ordering constraint. The v1 SDK still uses its own static `Templates` (GEN-31 moves it to the resolver); this ticket only reads names from it.
- The shim approach is deliberate. The toolchain has no `@tanstack/react-query` types, and a real install is not allowed (`--network none`). The shim is test-only and is never shipped. What it proves: the hooks call the real SDK methods with the real parameter types. What it does not prove: conformance with the library's exact generics. Say so in the PR; if reviewers want that too, a follow-up can add `@tanstack/react-query` to the toolchain image (GEN-19's vendor mechanism) and drop the shim.
