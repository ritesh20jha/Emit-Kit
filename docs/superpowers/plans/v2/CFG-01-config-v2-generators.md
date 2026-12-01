# CFG-01 · Config: v2 outputs, languages and fields

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The project config accepts the v2 outputs (Postman, mock, React Query, docs site), the Go, C# and Kotlin SDK languages and their package fields, and the generated-tests toggle, each gated by its feature flag. The worker maps them to generators and hands every new field to them through `PackageNames` and a new `GeneratorOptions` on `GeneratorContext`.

**Lane:** API · **Depends on:** [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/cfg-01`

**Spec:** v2 §6.1 (config fields), §6.2 (`outputs` gains) · **Flag:** per value, see the table in Interfaces (`OUTPUT_POSTMAN`, `OUTPUT_MOCK`, `OUTPUT_REACT_QUERY`, `OUTPUT_DOCS_SITE`, `SDK_GO`, `SDK_CSHARP`, `SDK_KOTLIN`). The config endpoints themselves stay on v1 rules.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V20__config_v2_fields.sql`
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/OutputKind.java`
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/ProjectConfig.java`
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/GeneratorId.java`
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/PackageNames.java`
- Create: `backend/generators/core/src/main/java/dev/emitkit/gen/core/GeneratorOptions.java`
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/GeneratorContext.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ConfigRequest.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ConfigResponse.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ConfigValidator.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ConfigService.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorSelection.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/RunGeneratorsStep.java`
- Modify (generated): `frontend/openapi.json`, `frontend/src/lib/api/generated/schema.d.ts`
- Modify (MSW fixture, so the SPA type-checks): `frontend/src/test/msw/handlers/projects.ts` (`config` gains the six fields: strings `null`, `generateTests: true`)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/CFG01ConfigV2ColumnsIT.java`, `backend/generators/core/src/test/java/dev/emitkit/gen/core/GeneratorContextOptionsTest.java`, `backend/api-app/src/test/java/dev/emitkit/api/projects/ConfigValidatorV2Test.java`, `backend/api-app/src/test/java/dev/emitkit/api/projects/CFG01ConfigV2IT.java`, `backend/worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorSelectionV2Test.java`
- Modify (tests): `backend/api-app/src/test/java/dev/emitkit/api/projects/ConfigRequestTest.java` (its `new ConfigRequest(...)` gains the six arguments), `backend/worker-app/src/test/java/dev/emitkit/worker/pipeline/WRK01PipelineRunnerTest.java` (`new RunGeneratorsStep(...)` at line ~738 gains a `FeatureFlags` mock; one new test)

## Interfaces

- **Consumes:** `FeatureFlag` enum (`dev.emitkit.common.flags`) and the `FeatureFlags` bean (`dev.emitkit.domain`) with `isEnabled(FeatureFlag, @Nullable String orgId)` and `Set<FeatureFlag> enabledFor(@Nullable String orgId)` (FLAG-01). It must be a bean in both api-app and worker-app; if it is not, stop and report to FLAG-01 instead of registering it here; `ProjectAccess.require(projectId, Permission)` returns the `Project` (its `getOrgId()` gives the org); `AppException`, `ErrorCode.VALIDATION_FAILED` (400) and `ErrorCode.GENERATOR_ERROR` (500).
- **Produces:**
- **Migration `V20__config_v2_fields.sql`** (expand only, every column nullable or defaulted):
  ```sql
  ALTER TABLE project_configs
      ADD COLUMN go_module_path      varchar(255),
      ADD COLUMN nuget_package_id    varchar(255),
      ADD COLUMN kotlin_group_id     varchar(255),
      ADD COLUMN kotlin_artifact_id  varchar(255),
      ADD COLUMN generate_tests      boolean NOT NULL DEFAULT true,
      ADD COLUMN docs_site_base_path varchar(255);
  ```
- **Java:** `OutputKind` = `SDK, CLI, MCP, DOCS, POSTMAN, MOCK, REACT_QUERY, DOCS_SITE`. `GeneratorId` appends `GO_SDK, CSHARP_SDK, KOTLIN_SDK, POSTMAN, MOCK, REACT_QUERY, DOCS_SITE`.
- `ProjectConfig` getters and setters: `goModulePath`, `nugetPackageId`, `kotlinGroupId`, `kotlinArtifactId`, `docsSiteBasePath` (`String`), `generateTests` (`boolean`, field initialised to `true`).
- `PackageNames` gains four trailing nullable components: `goModulePath, nugetPackageId, kotlinGroupId, kotlinArtifactId`. The existing five-argument constructor stays and delegates with `null`s, so the twelve existing call sites in generator tests and `CompileAllFixturesIT` do not change. Only `RunGeneratorsStep.names` passes nine arguments.
- **`GeneratorOptions`** (new, `dev.emitkit.gen.core`) and the `GeneratorContext` component that carries it. This is the only place generators read `docs_site_base_path` and `generate_tests` from. GEN-25, GEN-26, GEN-27, GEN-28 and PUB-02 consume it and add no context components of their own:
  ```java
  /** Per-run switches for generators. PUB-02 later appends directPublishGenerators. */
  public record GeneratorOptions(@Nullable String docsSiteBasePath, boolean generateTests) {
    /** What a context built with the five-argument constructor gets: no base path, no tests. */
    public static final GeneratorOptions DEFAULTS = new GeneratorOptions(null, false);
  }

  // GeneratorContext: new component `GeneratorOptions options` right after `ai`
  // (GEN-30 adds `TemplateOverrides templateOverrides` after it; whichever merges second keeps
  // the other's component and both helper methods).
  public record GeneratorContext(String outputDir, String version, PackageNames names,
      List<String> sdkLanguages, Optional<DocsAiAssistant> ai, GeneratorOptions options) {
    // compact constructor: requireNonNull(options, "options") next to the existing checks
    public GeneratorContext(String outputDir, String version, PackageNames names,
        List<String> sdkLanguages, Optional<DocsAiAssistant> ai) {      // kept, passes DEFAULTS
      this(outputDir, version, names, sdkLanguages, ai, GeneratorOptions.DEFAULTS);
    }
    public GeneratorContext withOptions(GeneratorOptions options) { /* copy with options */ }
  }
  ```
  Callers never call the canonical constructor; they write `new GeneratorContext(out, version, names, langs, ai).withOptions(o)`. `docsSiteBasePath` stays as stored (null when unset); GEN-25 normalises it and treats null as `/`.
- **`generateTests` resolution (worker):** `GeneratorOptions.generateTests = config.isGenerateTests() && flags.isEnabled(FeatureFlag.SDK_TESTS, project.getOrgId())`. The stored value defaults to `true` (spec §6.2: "default on"), so the flag alone decides until a user turns it off.
- **Config JSON** (`ConfigRequest` and `ConfigResponse`, camelCase, all new fields nullable except `generateTests`):

  | Field | Type | Rule |
  |---|---|---|
  | `goModulePath` | string\|null | required when `go` is in `sdkLanguages`; ≤ 255 chars |
  | `nugetPackageId` | string\|null | required when `csharp` is in `sdkLanguages`; ≤ 255 chars |
  | `kotlinGroupId` | string\|null | required when `kotlin` is in `sdkLanguages`; ≤ 255 chars |
  | `kotlinArtifactId` | string\|null | required when `kotlin` is in `sdkLanguages`; ≤ 255 chars |
  | `generateTests` | boolean\|null | null stores `true`; stored as sent otherwise |
  | `docsSiteBasePath` | string\|null | optional; when set must start with `/` and be ≤ 255 chars |

- **Flag table** (a value is accepted only when its flag is on for the project's org; otherwise `400 VALIDATION_FAILED` with the field named below):

  | Value | Flag | Field in error |
  |---|---|---|
  | `outputs`: `POSTMAN` | `OUTPUT_POSTMAN` | `outputs` |
  | `outputs`: `MOCK` | `OUTPUT_MOCK` | `outputs` |
  | `outputs`: `REACT_QUERY` | `OUTPUT_REACT_QUERY` | `outputs` |
  | `outputs`: `DOCS_SITE` | `OUTPUT_DOCS_SITE` | `outputs` |
  | `sdkLanguages`: `go` | `SDK_GO` | `sdkLanguages` |
  | `sdkLanguages`: `csharp` | `SDK_CSHARP` | `sdkLanguages` |
  | `sdkLanguages`: `kotlin` | `SDK_KOTLIN` | `sdkLanguages` |

- **Cross-field rules** (all in `ConfigValidator`, all collected, `400 VALIDATION_FAILED` with `errors[]` of `{field, message}`):
  - `REACT_QUERY` in `outputs` requires `typescript` in `sdkLanguages` → field `outputs`, message `React Query hooks need the TypeScript SDK.`
  - Missing required package field → field named in the table, message `goModulePath is required for go.`, `nugetPackageId is required for csharp.`, `kotlinGroupId is required for kotlin.`, `kotlinArtifactId is required for kotlin.` (the pattern of the existing `pypiName is required for python.`).
  - Format checks (only when the field is non-blank; each message names the field): `goModulePath` matches `^[A-Za-z0-9.\-_~]+(/[A-Za-z0-9.\-_~]+)*$` (`goModulePath must be a module path such as github.com/acme/pets-sdk.`; also rejected when any `/`-separated segment is `.` or `..`, same message); `nugetPackageId` matches `^[A-Za-z0-9_]+(\.[A-Za-z0-9_\-]+)*$` (`nugetPackageId must be a NuGet ID such as Acme.Pets.`); `kotlinGroupId` matches `^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$` (`kotlinGroupId must be a package name such as com.acme.`) and `kotlinArtifactId` matches `^[A-Za-z0-9][A-Za-z0-9_.\-]*$` (`kotlinArtifactId must contain only letters, digits, '.', '-' or '_'.`). These values end up in generated source and file paths (`go.mod`, `.csproj`, Kotlin `package`), so quotes, spaces, `..` segments and newlines are rejected here. CFG-02 mirrors the same patterns.
- **Worker mapping:** `sdkLanguages` `go`→`GO_SDK`, `csharp`→`CSHARP_SDK`, `kotlin`→`KOTLIN_SDK`; `outputs` `POSTMAN`→`POSTMAN`, `MOCK`→`MOCK`, `REACT_QUERY`→`REACT_QUERY`, `DOCS_SITE`→`DOCS_SITE`.
- `GeneratorRegistry.require(GeneratorId id) → Generator`: throws `AppException(GENERATOR_ERROR, "no generator is registered for " + id)` when no generator is registered. `RunGeneratorsStep` calls `require` instead of `get`, so the run fails with `GENERATOR_ERROR` when a flag is turned on before its generator merged.
- `ConfigValidator.check(ConfigRequest request, Set<FeatureFlag> enabled)` replaces the one-argument form (its only caller is `ConfigService.save`). `ConfigService` passes `flags.enabledFor(project.getOrgId())`.

## Tasks

### Task 1: Migration, entity and enums

- [ ] **Step 1: Write the failing test**

```java
// domain/src/test/java/dev/emitkit/domain/CFG01ConfigV2ColumnsIT.java
@Test void newColumns_defaultWhenUnset() {
  ProjectConfig saved = saveConfig(c -> { });           // helper saves a bare config
  ProjectConfig reloaded = reload(saved.getId());
  assertThat(reloaded.isGenerateTests()).isTrue();
  assertThat(reloaded.getGoModulePath()).isNull();
  assertThat(reloaded.getDocsSiteBasePath()).isNull();
}
@Test void goAndKotlinFields_roundTrip() {
  ProjectConfig saved = saveConfig(c -> {
    c.setGoModulePath("github.com/acme/pets-sdk");
    c.setKotlinGroupId("com.acme"); c.setKotlinArtifactId("pets-kt");
  });
  assertThat(reload(saved.getId()).getKotlinArtifactId()).isEqualTo("pets-kt");
}
@Test void outputKind_hasV2Values() {
  assertThat(OutputKind.values()).containsExactly(SDK, CLI, MCP, DOCS, POSTMAN, MOCK, REACT_QUERY, DOCS_SITE);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.CFG01ConfigV2ColumnsIT'`

- [ ] **Step 3: Implement**
  - Add `V20__config_v2_fields.sql` exactly as in Interfaces.
  - `ProjectConfig`: add the five `String` fields and `generateTests` with `@Column` names from the migration (`go_module_path`, `nuget_package_id`, `kotlin_group_id`, `kotlin_artifact_id`, `docs_site_base_path`, `generate_tests`). Initialise `private boolean generateTests = true;` and mirror the column default in the comment above it, as the existing fields do.
  - `OutputKind`: append the four values. `GeneratorId`: append the seven values.
  - `PackageNames`: add the four trailing components, and the five-argument constructor that delegates `this(npmScope, npmName, pypiName, mavenGroupId, mavenArtifactId, null, null, null, null)`.
  - Add `GeneratorOptions` and the `GeneratorContext` component, five-argument constructor and `withOptions` exactly as in Interfaces. Add `GeneratorContextOptionsTest`:
    ```java
    @Test void fiveArgConstructor_usesDefaults() {
      var ctx = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty());
      assertThat(ctx.options()).isEqualTo(GeneratorOptions.DEFAULTS);
      assertThat(ctx.options().generateTests()).isFalse();
    }
    @Test void withOptions_keepsEveryOtherComponent() {
      var ctx = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of("go"), Optional.empty())
          .withOptions(new GeneratorOptions("/docs/", true));
      assertThat(ctx.options().docsSiteBasePath()).isEqualTo("/docs/");
      assertThat(ctx.sdkLanguages()).containsExactly("go");
    }
    @Test void packageNames_fiveArgConstructor_leavesV2CoordinatesNull() {
      assertThat(new PackageNames(null, "pets", null, null, null).goModulePath()).isNull();
    }
    ```
  - Do not touch `GeneratorSelection` here; Task 4 makes its `switch` exhaustive.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.CFG01ConfigV2ColumnsIT' :generators:core:test :generators:compile-tests:compileTestJava` (the last proves the five-argument call sites still compile)

- [ ] **Step 5: Commit**: `git commit -m "feat(api): config v2 columns, output kinds and generator ids"`

### Task 2: Validator rules behind flags

- [ ] **Step 1: Write the failing test**

```java
// api-app/src/test/java/dev/emitkit/api/projects/ConfigValidatorV2Test.java
@Test void goLanguage_flagOff_rejectedOnSdkLanguages() {
  var e = catchThrowable(() -> ConfigValidator.check(req(sdk(), "go"), Set.of()));
  assertFieldError(e, "sdkLanguages", "go is not available.");
}
@Test void goLanguage_flagOn_withoutModulePath_namesGoModulePath() {
  var e = catchThrowable(() -> ConfigValidator.check(req(sdk(), "go"), Set.of(SDK_GO)));
  assertFieldError(e, "goModulePath", "goModulePath is required for go.");
}
@Test void postmanOutput_flagOff_rejectedOnOutputs() {
  var e = catchThrowable(() -> ConfigValidator.check(reqOutputs(OutputKind.POSTMAN), Set.of()));
  assertFieldError(e, "outputs", "POSTMAN is not available.");
}
@Test void reactQuery_withoutTypescript_rejected() {
  var e = catchThrowable(() -> ConfigValidator.check(reqOutputs(OutputKind.REACT_QUERY, "python"), Set.of(OUTPUT_REACT_QUERY)));
  assertFieldError(e, "outputs", "React Query hooks need the TypeScript SDK.");
}
@Test void kotlin_flagOn_withBothCoordinates_accepted() {
  assertThatCode(() -> ConfigValidator.check(kotlin("com.acme", "pets-kt"), Set.of(SDK_KOTLIN))).doesNotThrowAnyException();
}
@Test void docsSiteBasePath_withoutLeadingSlash_rejected() {
  var e = catchThrowable(() -> ConfigValidator.check(docsSite("docs/"), Set.of(OUTPUT_DOCS_SITE)));
  assertFieldError(e, "docsSiteBasePath", "docsSiteBasePath must start with a slash.");
}
@Test void goModulePath_withQuote_rejected() {
  var e = catchThrowable(() -> ConfigValidator.check(go("github.com/acme/\"x"), Set.of(SDK_GO)));
  assertFieldError(e, "goModulePath", "goModulePath must be a module path such as github.com/acme/pets-sdk.");
}
@Test void goModulePath_withDotDotSegment_rejected() {
  var e = catchThrowable(() -> ConfigValidator.check(go("github.com/../x"), Set.of(SDK_GO)));
  assertFieldError(e, "goModulePath", "goModulePath must be a module path such as github.com/acme/pets-sdk.");
}
@Test void kotlinArtifactId_startingWithDot_rejected() {
  var e = catchThrowable(() -> ConfigValidator.check(kotlin("com.acme", "..x"), Set.of(SDK_KOTLIN)));
  assertFieldError(e, "kotlinArtifactId", "kotlinArtifactId must contain only letters, digits, '.', '-' or '_'.");
}
@Test void v1Request_noFlags_accepted() {        // every flag off: a v1 config still saves
  assertThatCode(() -> ConfigValidator.check(req(sdk(), "typescript"), Set.of())).doesNotThrowAnyException();
}
// helpers: req/reqOutputs/kotlin/go/docsSite build a ConfigRequest with the 19 components;
// assertFieldError reads ((AppException) e).extra().get("errors") (a List<Map<String,String>>) and asserts it
// holds exactly one entry equal to {field, message}.
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.projects.ConfigValidatorV2Test'`

- [ ] **Step 3: Implement**
  - Change `ConfigValidator.check` to take `Set<FeatureFlag> enabled`. Keep the existing v1 rules unchanged.
  - Language table: `typescript`, `python`, `java` always allowed; `go`, `csharp`, `kotlin` allowed only when their flag is in `enabled`. Any other language, or a disabled one, adds a `sdkLanguages` error (`<language> is not available.` for disabled ones, the existing `Unknown SDK language` for others).
  - Output table: for each of `POSTMAN, MOCK, REACT_QUERY, DOCS_SITE` in `request.outputs()`, add an `outputs` error `<KIND> is not available.` when its flag is not enabled.
  - Add the required-field, length and format checks from Interfaces. Run a language's required-field and format checks only when that language is in `enabled`, so a flag-off `go` reports `go is not available.` once and no `goModulePath` error. Use the existing `checkLength` helper for the 255 limit, `isBlank` for presence and `error(errors, field, message)` to add each one. Precompile the four patterns as `static final Pattern`s.
  - `docsSiteBasePath`: when non-blank, must start with `/` (message `docsSiteBasePath must start with a slash.`).
  - Keep the single `throw` at the end of `check` so every violation is returned together.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.projects.ConfigValidatorV2Test' --tests 'dev.emitkit.api.projects.ConfigRequestTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): validate v2 outputs and languages behind flags"`

### Task 3: Request, response, service and contract

- [ ] **Step 1: Write the failing test**

```java
// api-app/src/test/java/dev/emitkit/api/projects/CFG01ConfigV2IT.java  (Testcontainers, like PRJ04ConfigIT)
// Same setup as PRJ04ConfigIT (MockMvc, RedisTestConfig, PostgresTestConfig, putConfig/changes/errorsOf helpers),
// plus `@MockitoBean FeatureFlags flags;` stubbed per test.
@Test void saveGoWithFlagOff_returns400WithSdkLanguagesError() throws Exception {
  when(flags.enabledFor(ORG_ID)).thenReturn(Set.of());
  var res = putConfig(octo, changes("sdkLanguages", List.of("typescript", "go"), "goModulePath", "github.com/acme/pets-sdk"));
  assertThat(errorsOf(res.andExpect(status().isBadRequest())).fields()).containsExactly("sdkLanguages");
}
@Test void saveGoWithFlagOn_persistsModulePath() throws Exception {
  when(flags.enabledFor(ORG_ID)).thenReturn(Set.of(SDK_GO));
  putConfig(octo, changes("sdkLanguages", List.of("typescript", "go"), "goModulePath", "github.com/acme/pets-sdk"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.goModulePath").value("github.com/acme/pets-sdk"));
}
@Test void generateTestsNull_storesTrue() throws Exception {
  putConfig(octo, changes("generateTests", null)).andExpect(jsonPath("$.generateTests").value(true));
}
@Test void generateTestsFalse_storedAsSent() throws Exception {
  putConfig(octo, changes("generateTests", false)).andExpect(jsonPath("$.generateTests").value(false));
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.projects.CFG01ConfigV2IT'`

- [ ] **Step 3: Implement**
  - `ConfigRequest`: append `goModulePath`, `nugetPackageId`, `kotlinGroupId`, `kotlinArtifactId`, `docsSiteBasePath` (`@Nullable String`, with the `@Schema(types = {"string", "null"})` annotation used by the other nullable fields) and `generateTests` (`@Schema(types = {"boolean", "null"}) @Nullable Boolean`). Update `toString()` to include the new fields (the API key stays redacted). Update the one other constructor call, `ConfigRequestTest`, with six `null`s.
  - `ConfigResponse`: append the same six components with `@Schema(requiredMode = REQUIRED, ...)` as the existing ones; `generateTests` is `boolean`, required.
  - `ConfigService.save`: take the project from `projectAccess.require(projectId, Permission.CONFIG_EDIT)` (it already returns it), then call `ConfigValidator.check(request, flags.enabledFor(project.getOrgId()))`. Inject `FeatureFlags` as a fifth constructor argument; `ConfigService` is only built by Spring, so no test constructs it.
  - `append`: set the six new fields on `ProjectConfig`; `generateTests = request.generateTests() == null || request.generateTests()`; `nullIfBlank` for the strings. `toResponse` maps them back.
  - Regenerate the contract: `scripts/export-openapi.sh`, then `cd frontend && pnpm gen:api`. Add the six fields to the MSW `config` fixture so `pnpm tsc --noEmit` stays green. Commit `frontend/openapi.json`, `frontend/src/lib/api/generated/schema.d.ts` and the fixture in this task. `OpenApiSnapshotTest` now fails until the export is committed, which is the contract check.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.projects.*' --tests 'dev.emitkit.api.OpenApiSnapshotTest'` (the full `projects` package, so v1 config tests stay green), then `cd frontend && pnpm tsc --noEmit`.

- [ ] **Step 5: Commit**: `git commit -m "feat(api): config v2 fields in request, response and contract"`

### Task 4: Worker mapping and missing-generator guard

- [ ] **Step 1: Write the failing test**

```java
// worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorSelectionV2Test.java
@Test void goLanguage_selectsGoSdk() {
  assertThat(GeneratorSelection.select(List.of(OutputKind.SDK), List.of("go")))
      .containsExactlyInAnyOrder(GeneratorId.GO_SDK, GeneratorId.WORKFLOWS);
}
@Test void postmanAndDocsSite_mapToOwnIds() {
  assertThat(GeneratorSelection.select(List.of(OutputKind.POSTMAN, OutputKind.DOCS_SITE), List.of()))
      .containsExactlyInAnyOrder(GeneratorId.POSTMAN, GeneratorId.DOCS_SITE);
}
@Test void require_unregisteredGenerator_failsWithGeneratorError() {
  var registry = new GeneratorRegistry(List.of());
  assertThatThrownBy(() -> registry.require(GeneratorId.GO_SDK))
      .isInstanceOf(AppException.class)
      .extracting("code").isEqualTo(ErrorCode.GENERATOR_ERROR);
}

// worker-app/src/test/java/dev/emitkit/worker/pipeline/WRK01PipelineRunnerTest.java (new test in the
// RunGeneratorsStep group, which records every GeneratorContext in `contexts`)
@Test void generatorOptions_comeFromConfigAndSdkTestsFlag() {
  when(flags.isEnabled(eq(FeatureFlag.SDK_TESTS), any())).thenReturn(true);
  configure(List.of(OutputKind.CLI), List.of(), null);
  ProjectConfig config = configs.findById(reload().getConfigId()).orElseThrow();
  config.setDocsSiteBasePath("/pets/");
  config.setGoModulePath("github.com/acme/pets");
  configs.saveAndFlush(config);
  runner().run(runId);
  GeneratorContext ctx = contexts.getFirst();
  assertThat(ctx.options()).isEqualTo(new GeneratorOptions("/pets/", true));
  assertThat(ctx.names().goModulePath()).isEqualTo("github.com/acme/pets");
}
@Test void generateTests_falseWhileSdkTestsFlagOff() {      // the mock's default answer is false
  configure(List.of(OutputKind.CLI), List.of(), null);
  runner().run(runId);
  assertThat(contexts.getFirst().options().generateTests()).isFalse();
}
@Test void generateTests_falseWhenConfigTurnsItOff() { /* flag on, config.setGenerateTests(false) → false */ }
```
(Both new tests go in the `WRK06RunGenerators` nested class, which owns `contexts`, `configure(outputs, languages, aiKey)`, `runner()` and `runId`. Declare `private final FeatureFlags flags = mock(FeatureFlags.class);` there and pass it from `runner()`.)

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.GeneratorSelectionV2Test'`

- [ ] **Step 3: Implement**
  - `GeneratorSelection.SDK_LANGUAGES`: add `go`, `csharp`, `kotlin`. In the `switch`, add `POSTMAN`, `MOCK`, `REACT_QUERY`, `DOCS_SITE` cases. The switch must stay exhaustive, so the compiler flags any missed value.
  - `GeneratorRegistry`: add `public Generator require(GeneratorId id)` as specified. Leave `get` as is.
  - `RunGeneratorsStep.generate`: call `registry.require(id)`.
  - `RunGeneratorsStep.names`: pass `config.getGoModulePath()`, `config.getNugetPackageId()`, `config.getKotlinGroupId()`, `config.getKotlinArtifactId()` as the trailing `PackageNames` arguments.
  - `RunGeneratorsStep`: inject `FeatureFlags` as a sixth constructor argument. Build the context as `new GeneratorContext(...five args...).withOptions(new GeneratorOptions(config.getDocsSiteBasePath(), config.isGenerateTests() && flags.isEnabled(FeatureFlag.SDK_TESTS, ctx.project().getOrgId())))`.
  - `WRK01PipelineRunnerTest.runner()`: pass a `mock(FeatureFlags.class)` (default `false`) to `new RunGeneratorsStep(...)`; the two tests above stub it.
  - No generator module is added here. GEN-13, GEN-15 and GEN-17 register their own generators.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.*' --tests 'dev.emitkit.worker.pipeline.WRK01PipelineRunnerTest'`, then `cd backend && ./gradlew :worker-app:test` (the context loads with the new `FeatureFlags` dependency).

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): map v2 outputs and languages, fail on missing generator"`

---

## Done when

- [ ] All tasks above are committed on `ticket/cfg-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] With every v2 flag off, a v1 config save and a v1 run behave exactly as before (`ConfigRequestTest`, `PRJ04ConfigIT` and the existing `WRK01PipelineRunnerTest` cases pass with only the constructor-argument edits listed in Files).
- [ ] The feature is off by default behind each value's flag (see the flag table) and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: migration V20, the six config fields, the seven `GeneratorId`s, the four `OutputKind`s, `PackageNames` coordinates, `GeneratorOptions` with `GeneratorContext.options()` / `withOptions`, and `GeneratorRegistry.require`.
