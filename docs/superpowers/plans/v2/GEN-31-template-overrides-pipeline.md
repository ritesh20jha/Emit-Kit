# GEN-31 · Template overrides in the pipeline + v1 generators read overrides

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When `TEMPLATE_OVERRIDES` is on for the org, the worker fetches `.emitkit/templates/**` at the run's commit, passes the overrides into every generator, and stores what it found on the run. The seven v1 generators render through the resolver, so overrides reach them. Outdated override contracts become lint results on the run.

**Lane:** WRK · **Depends on:** [GEN-30](GEN-30-template-resolver.md), [SRC-04](SRC-04-worker-per-source.md), [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-31`

**Spec:** v2 §6.3 · **Flag:** `TEMPLATE_OVERRIDES` (off: the run fetches no templates, every generator gets `TemplateOverrides.NONE`, and the output is identical to v1)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/domain/src/main/java/dev/emitkit/domain/TemplateOverridesOutput.java` (step output record; the API reads it in [GEN-33](GEN-33-template-overrides-list.md))
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchOutput.java` (adds `templateOverrides`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchSpecStep.java` (lists and fetches `.emitkit/templates/**` when the flag is on)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/ParseSpecStep.java` (keeps `templateOverrides` when it drops `content`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/RunGeneratorsStep.java` (builds `TemplateOverrides`, passes it into `GeneratorContext`, stores the summary, saves outdated-contract lint results)
- Modify: `backend/generators/typescript-sdk/src/main/java/dev/emitkit/gen/typescriptsdk/TypeScriptSdkGenerator.java`, `.../python-sdk/.../PythonSdkGenerator.java`, `.../java-sdk/.../JavaSdkGenerator.java`, `.../cli/.../CliGenerator.java`, `.../mcp/.../McpGenerator.java`, `.../docs/.../DocsGenerator.java`, `.../docs/.../Examples.java`, `.../workflows/.../WorkflowsGenerator.java` (static `Templates` replaced by `Templates.forGenerator(name, ctx.templateOverrides())`, created in `generate`)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/TemplateOverridesOutputTest.java`
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/WRK03FetchParseTest.java` (add cases)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/RunGeneratorsStepTest.java` (created in GEN-30; add cases)
- Test: `*/src/test/java/.../<Generator>OverridesTest.java` in each of the seven generator modules (one class each)

## Interfaces

- **Consumes:** `TemplateOverrides`, `TemplateOverrides.TemplateOverride`, `Templates.forGenerator(String, TemplateOverrides)`, `Generator.templateName()`, `Generator.templateContractVersion()`, `ErrorCode.TEMPLATE_LIMIT` (all GEN-30); `GeneratorContext` (its `templateOverrides` component, GEN-30); `VcsClient.listBlobShas(repo, ref, pathPrefix)` and `VcsClient.getFile(repo, path, ref)` (existing); `FeatureFlags.isEnabled(FeatureFlag.TEMPLATE_OVERRIDES, orgId)` (FLAG-01); `LintResultRepository` and `LintResult` (domain, existing); `StepOutputs` and `RunContext.output(...)` (worker, existing).
- **Ordering with CFG-01:** the `GeneratorContext` construction in `RunGeneratorsStep` passes every component that exists on main when this ticket merges. CFG-01 adds `options`. Whoever merges second adds its component last and keeps earlier constructors (GEN-30 rule).
- **Produces:**

```java
// domain: dev.emitkit.domain.TemplateOverridesOutput (record; stored as the RUN_GENERATORS step output)
public record TemplateOverridesOutput(List<TemplateOverrideSummary> overrides, List<TemplateFinding> findings) {}
public record TemplateOverrideSummary(String generator, String template, String path,
    @Nullable Integer contractVersion, boolean outdated) {}
public record TemplateFinding(String ruleId, String severity, String path,
    @Nullable Integer line, String message) {}   // ruleId "template-contract-outdated", severity "WARNING"

// worker: FetchOutput gains (last component); null maps to Map.of() in the compact constructor
public record FetchOutput(String commitSha, @Nullable String content, Map<String, String> templateOverrides) {}

// worker: RunGeneratorsStep.Output gains (last component); null when no overrides were detected
public record Output(int fileCount, String generationId, @Nullable TemplateOverridesOutput templateOverrides) {}
```

- **Run lint results:** each finding is saved as a `LintResult` with `runId`, `ruleId`, `Severity.WARNING`, `jsonPath` = the override path, and `message`. The `line` is appended to the message as `" (line N)"` when present.
- **Limits (FetchSpecStep):** at most 200 matching files and 1 048 576 bytes summed over UTF-8 contents. A breach fails the run with `ErrorCode.TEMPLATE_LIMIT` and message `"more than 200 template files under .emitkit/templates"` or `"template files exceed 1 MB"`.
- **Path filter (FetchSpecStep):** only blob paths matching `^\.emitkit/templates/[^/]+/[^/]+\.mustache$` are fetched. Other paths under `.emitkit/templates/` are skipped with one warning each on the run log.
- **Migration rule:** each v1 generator replaces its `private static final Templates TEMPLATES = Templates.forGenerator("x");` with `Templates templates = Templates.forGenerator("x", ctx.templateOverrides());` in `generate`, and passes `templates` to any helper that used the static. With `TemplateOverrides.NONE`, output is byte-identical to the v1 goldens.

## Tasks

### Task 1: Domain output records

- [ ] **Step 1: Write the failing test**

```java
// backend/domain/src/test/java/dev/emitkit/domain/TemplateOverridesOutputTest.java
@Test void roundTripsThroughJson() {
  var out = new TemplateOverridesOutput(
      List.of(new TemplateOverrideSummary("typescript-sdk", "client.ts",
          ".emitkit/templates/typescript-sdk/client.ts.mustache", 0, true)),
      List.of(new TemplateFinding("template-contract-outdated", "WARNING",
          ".emitkit/templates/typescript-sdk/client.ts.mustache", null,
          "template declares no emitkit-contract version; generator typescript-sdk is at contract 1")));
  assertThat(JSON.readValue(JSON.writeValueAsString(out), TemplateOverridesOutput.class)).isEqualTo(out);
}
@Test void emptyRecordRoundTrips() { /* new TemplateOverridesOutput(List.of(), List.of()) round-trips */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*TemplateOverridesOutputTest'`

- [ ] **Step 3: Implement** the three records in `domain` as plain records with no JPA annotations. `JSON` is a Jackson 3 `JsonMapper` in the test, matching the other step-output tests.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): template override step output records"`

### Task 2: Fetch and limit the templates

- [ ] **Step 1: Write the failing test** (in `WRK03FetchParseTest`)

```java
@Test void flagOff_fetchesNoTemplates() { /* FeatureFlags off → vcs.listBlobShas never called; FetchOutput.templateOverrides() empty */ }
@Test void flagOn_fetchesMatchingPathsAtCommit() {
  // listBlobShas returns {".emitkit/templates/typescript-sdk/client.ts.mustache": "sha1",
  //   ".emitkit/templates/x/y/z.mustache": "sha2", ".emitkit/templates/README.md": "sha3"}
  // → getFile called once, with ref = commitSha;
  //   templateOverrides() == Map.of(".emitkit/templates/typescript-sdk/client.ts.mustache", <content>)
}
@Test void over200Files_failsTemplateLimit() { /* 201 matching paths → Fail TEMPLATE_LIMIT, message "more than 200 template files under .emitkit/templates" */ }
@Test void over1MbTotal_failsTemplateLimit() { /* two 600 KB files → Fail TEMPLATE_LIMIT, message "template files exceed 1 MB" */ }
@Test void nullTemplateMap_readsAsEmpty() { /* new FetchOutput("sha", "x", null).templateOverrides() is Map.of() */ }
@Test void overridesSurviveSnapshotTrim() { /* the ParseSpecStep path that drops content keeps templateOverrides */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*WRK03FetchParseTest'`

- [ ] **Step 3: Implement**
  - `FetchOutput`: add the component and the null-to-empty compact constructor.
  - `FetchSpecStep.fetch`: after the spec is read, `if (FeatureFlags.isEnabled(FeatureFlag.TEMPLATE_OVERRIDES, project.getOrgId()))`, list with `vcs.listBlobShas(repo, commitSha, ".emitkit/templates/")`, filter by the path regex, enforce both limits, and read each file with `vcs.getFile(repo, path, commitSha)`. A file that vanishes between list and read fails with `SPEC_NOT_FOUND`.
  - `ParseSpecStep`: wherever it rewrites the FETCH_SPEC output without `content` (the snapshot transaction), copy `templateOverrides` into the new `FetchOutput`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): fetch .emitkit/templates at the run commit behind TEMPLATE_OVERRIDES"`

### Task 3: Pass overrides into generators, store the summary, save lint results

- [ ] **Step 1: Write the failing test** (in `RunGeneratorsStepTest`)

```java
@Test void flagOff_generatorsReceiveNoOverrides() { /* captured GeneratorContext.templateOverrides() == TemplateOverrides.NONE; output.templateOverrides() == null */ }
@Test void flagOn_generatorsReceiveOverridesAndStoreSummary() {
  // FETCH_SPEC output holds "typescript-sdk/client.ts" with "{{! emitkit-contract: 1 }}"; fake generator templateName "typescript-sdk", contract 1
  // → captured ctx.templateOverrides().entries() has one entry;
  //   output.templateOverrides().overrides() == [summary(contractVersion 1, outdated false)]; findings empty; no LintResult rows
}
@Test void outdatedOverride_addsWarningFindingAndLintResult() {
  // contract 0 declared; generator contract 1 → finding ruleId "template-contract-outdated", severity "WARNING", outdated true;
  // one LintResult row saved with runId, ruleId, Severity.WARNING, jsonPath = the override path
}
@Test void templateLimitFromRender_failsRunWithTemplateLimitCode() { /* as in GEN-30 */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*RunGeneratorsStepTest'`

- [ ] **Step 3: Implement** in `RunGeneratorsStep.execute`:
  - Read `FetchOutput` with `ctx.output(FETCH_SPEC, FetchOutput.class)`. When the map is empty, use `TemplateOverrides.NONE`. Otherwise `TemplateOverrides.fromRepoFiles(fetched.templateOverrides())`.
  - Pass the overrides into the `GeneratorContext` as its `templateOverrides` component.
  - For each selected generator, `registry.get(id)` gives `templateName()` and `templateContractVersion()`. Run `overrides.contractFindings(name, version)` and turn each into a `TemplateFinding`. Mark the matching overrides `outdated`.
  - Save each finding as a `LintResult` through `LintResultRepository`.
  - `Output` gains `templateOverrides`. It is null when there are no overrides.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): generators get template overrides; run stores summary and lint results"`

### Task 4: The v1 generators render through the resolver

- [ ] **Step 1: Write the failing test** (one class per generator module; TypeScript shown, the others follow it)

```java
// backend/generators/typescript-sdk/src/test/java/dev/emitkit/gen/typescriptsdk/TypescriptSdkOverridesTest.java
class TypescriptSdkOverridesTest {
  @Test void overrideReplacesBuiltInTemplate() {
    var overrides = TemplateOverrides.fromRepoFiles(Map.of(
        ".emitkit/templates/typescript-sdk/README.md.mustache", "CUSTOM {{title}}\n"));
    var files = new TypeScriptSdkGenerator().generate(FixtureSpecs.load("petstore"), ctx(overrides));
    assertThat(file(files, "sdk/typescript/README.md").content()).startsWith("CUSTOM ");
  }
  @Test void noOverrides_outputEqualsGolden() {
    GoldenFiles.assertMatches("petstore", new TypeScriptSdkGenerator().generate(FixtureSpecs.load("petstore"), ctx(TemplateOverrides.NONE)));
  }
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:typescript-sdk:test --tests '*TypescriptSdkOverridesTest'` (and the same for the six other modules)

- [ ] **Step 3: Implement** the migration rule in each of the seven generator classes. `DocsGenerator` passes its `templates` into `Examples`, which takes it as a parameter and no longer reads a static field. An override with a template name the generator never renders is not an error; it is unused.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:core:test :generators:typescript-sdk:test :generators:python-sdk:test :generators:java-sdk:test :generators:cli:test :generators:mcp:test :generators:docs:test :generators:workflows:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): v1 generators render through the template resolver"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-31`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Every v1 golden passes unchanged.
- [ ] The feature is off by default behind `TEMPLATE_OVERRIDES`. With it off, the run fetches nothing extra and output is identical to v1.
- [ ] PR description lists what this ticket **Produces** (the three output records, the `FetchOutput` and `Output` fields, the lint result shape) so [GEN-33](GEN-33-template-overrides-list.md) can start.
