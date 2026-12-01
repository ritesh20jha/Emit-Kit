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
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchSpecStep.java` (lists and fetches `.emitkit/templates/**` when the flag is on; constructor gains `FeatureFlags`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/ParseSpecStep.java` (both places that replace the FETCH_SPEC output with `Map.of("commitSha", ...)` keep `templateOverrides` too)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/RunGeneratorsStep.java` (builds `TemplateOverrides`, passes it into `GeneratorContext`, stores the summary, saves outdated-contract lint results; constructor gains `GenerationRunRepository`, `LintResultRepository`, `PlatformTransactionManager`)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/LintResultRepository.java` (adds `deleteByRunIdAndRuleId`)
- Modify (generators): `.../typescript-sdk/.../TypeScriptSdkGenerator.java` and `TsResources.java`, `.../python-sdk/.../PythonSdkGenerator.java` and `PyResources.java`, `.../java-sdk/.../JavaSdkGenerator.java`, `.../cli/.../CliGenerator.java`, `.../mcp/.../McpGenerator.java`, `.../docs/.../DocsGenerator.java`, `DocsView.java` and `Examples.java`, `.../workflows/.../WorkflowsGenerator.java` (the static `Templates` field is removed; `generate` builds `Templates.forGenerator(templateName(), ctx.templateOverrides())` and hands it to the helpers that rendered through the static)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/TemplateOverridesOutputTest.java`
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/WRK03FetchParseTest.java` (add cases; line ~521 `new FetchSpecStep(runs, transactions)` gains a `FeatureFlags` argument)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/pipeline/WRK01PipelineRunnerTest.java` (add cases to the existing `@Nested WRK06RunGenerators` group; line ~738 `new RunGeneratorsStep(...)` gains the new arguments)
- Test: `*/src/test/java/.../<Generator>OverridesTest.java` in each of the seven generator modules (one class each)

## Interfaces

- **Consumes:** `TemplateOverrides`, `TemplateOverrides.TemplateOverride`, `Templates.forGenerator(String, TemplateOverrides)`, `Generator.templateName()`, `Generator.templateContractVersion()`, `ErrorCode.TEMPLATE_LIMIT` (all GEN-30); `GeneratorContext` (its `templateOverrides` component, GEN-30); `VcsClient.listBlobShas(repo, ref, pathPrefix)` and `VcsClient.getFile(repo, path, ref)` (existing); `FeatureFlags.isEnabled(FeatureFlag.TEMPLATE_OVERRIDES, orgId)` (FLAG-01); `LintResultRepository` and `LintResult` (domain, existing); `StepOutputs` and `RunContext.output(...)` (worker, existing).
- **Ordering with CFG-01:** `RunGeneratorsStep` builds the context as `new GeneratorContext(five args).withTemplateOverrides(overrides)` and never calls the canonical constructor, so the component order (`..., ai, options, templateOverrides`, see GEN-30) does not matter here. CFG-01 chains `.withOptions(...)` in the same expression and adds a `FeatureFlags` constructor argument to `RunGeneratorsStep`; whichever merges second keeps the other's arguments. GEN-31 does not use that `FeatureFlags` (the flag decision is made in FETCH_SPEC).
- **Produces:**

```java
// domain: dev.emitkit.domain.TemplateOverridesOutput (record; stored as the RUN_GENERATORS step output)
public record TemplateOverridesOutput(List<TemplateOverrideSummary> overrides, List<TemplateFinding> findings) {}
public record TemplateOverrideSummary(String generator, String template, String path,
    @Nullable Integer contractVersion, boolean outdated) {}
public record TemplateFinding(String ruleId, String severity, String path,
    @Nullable Integer line, String message) {}   // ruleId "template-contract-outdated", severity "WARNING"

// worker: FetchOutput gains (last component); null maps to Map.of() in the compact constructor
public record FetchOutput(String commitSha, @Nullable String content, Map<String, String> templateOverrides) {
  public FetchOutput(String commitSha, @Nullable String content) { this(commitSha, content, Map.of()); } // kept
}

// worker: RunGeneratorsStep.Output gains (last component); null when no overrides were detected
public record Output(int fileCount, String generationId, @Nullable TemplateOverridesOutput templateOverrides) {
  public Output(int fileCount, String generationId) { this(fileCount, generationId, null); } // kept: WRK01/WRK11 tests build it
}

// domain: LintResultRepository gains (Spring Data derived delete; call inside a transaction)
void deleteByRunIdAndRuleId(String runId, String ruleId);
```

- **Run lint results:** each finding is saved as a `dev.emitkit.domain.LintResult` with `runId`, `ruleId`, `dev.emitkit.domain.Severity.WARNING` (the domain enum, not the spec-engine one; map by name as `LintSpecStep` does), `jsonPath` = the override path, and `message`. The `line` is appended to the message as `" (line N)"` when present. The save runs in one transaction like `LintSpecStep.store`: lock the run with `runs.findByIdForUpdate`, return `StepResult.Park` if it is terminal, call `lintResults.deleteByRunIdAndRuleId(runId, "template-contract-outdated")` first (so a retried step does not duplicate rows, and LINT_SPEC's own rows stay), then `saveAll`. These warnings never fail the run, and they show in the run's lint counts.
- **Limits (FetchSpecStep):** at most 200 matching files and 1 048 576 bytes summed over UTF-8 contents. Both are checked while reading, so a huge file is never fully buffered: the count is checked on the listing, and the running byte total is checked after each read and stops at the first read that passes the limit. A breach fails the run with `ErrorCode.TEMPLATE_LIMIT` and message `"more than 200 template files under .emitkit/templates"` or `"template files exceed 1 MB"`.
- **Path filter (FetchSpecStep):** only blob paths for which `TemplateOverrides.isOverridePath(path)` (GEN-30) is true are fetched; that is the same rule `fromRepoFiles` enforces, so a fetched path can never make `fromRepoFiles` throw. Other paths under `.emitkit/templates/` (the README, for example) are skipped with one `ctx.log().warn(...)` each.
- **Reading the output in RunGeneratorsStep:** `ctx.output(FETCH_SPEC, FetchOutput.class)` can be empty (the WRK06 test group starts the run at RUN_GENERATORS with no FETCH_SPEC output). Empty and an empty map both mean `TemplateOverrides.NONE`; neither throws.
- **Migration rule:** each v1 generator drops `private static final Templates TEMPLATES = Templates.forGenerator("x");`. `generate` creates `Templates templates = Templates.forGenerator(templateName(), ctx.templateOverrides());` once per call and passes it to every helper that rendered through the static. The private static helpers that took `(path, template, view)` gain a leading `Templates templates` parameter; `TsResources.render` and `PyResources.files` already take one; `DocsView.of` and `Examples.render` gain it. `TsResources.groups(...)` and the method-name helper (`TsNames.methodName` plus the per-group `unique` step used by `TsResources.render`) keep their names, signatures and results, because GEN-24 reads resource and method names from them; only the `Templates` argument changes. A generator instance stays stateless (the registry holds one instance across threads). With `TemplateOverrides.NONE` the output is byte-identical to the v1 goldens, and the existing golden tests in each module (`matchesGolden`, etc.) already prove it, so no new golden is added.
- **Template names the v1 generators render** (override file = `.emitkit/templates/{templateName}/{name}.mustache`): typescript-sdk `client.ts, custom-index.ts, errors.ts, index.ts, package.json, README.md, resource.ts, tsconfig.json, types.ts`; python-sdk `client.py, custom__init__.py, errors.py, __init__.py, models.py, pyproject.toml, README.md, resource.py`; java-sdk `ApiException.java, build.gradle.kts, ClientConfig.java, Client.java, custom-package-info.java, exception-subclass.java, Model.java, README.md, settings.gradle.kts`; cli `command.ts, index.ts, package.json, README.md, tsconfig.json`; mcp `package.json, README.md, server.ts, tools.ts, tsconfig.json`; docs `index.md, tag.md, examples/curl, examples/java, examples/python, examples/typescript`; workflows `publish-maven.yml, publish-npm.yml, publish-pypi.yml`.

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

- [ ] **Step 1: Write the failing test** (in `WRK03FetchParseTest`; its VCS is `InMemoryVcsClient`, its `commit(path, content)` helper commits one file, and `runner()` builds the real FetchSpecStep and ParseSpecStep. Add `FeatureFlags` to `runner()` as a stub that answers `isEnabled(TEMPLATE_OVERRIDES, orgId)` from a field `templatesOn`)

```java
@Test void flagOff_fetchesNoTemplates() {
  // templatesOn=false, the repo holds .emitkit/templates/typescript-sdk/client.ts.mustache
  // → FETCH_SPEC output templateOverrides() is empty
}
@Test void flagOn_fetchesOnlyOverridePathsAtTheRunCommit() {
  // templatesOn=true; commit spec + ".emitkit/templates/typescript-sdk/client.ts.mustache" ("A"),
  //   ".emitkit/templates/docs/examples/curl.mustache" ("B"), ".emitkit/templates/README.md" ("C"),
  //   ".emitkit/templates/x/y.md" ("D")
  // → templateOverrides() == the first two (path → content); README.md and y.md skipped with one warn each
}
@Test void templatesAreReadAtTheRunCommit_notTheBranchHead() {
  // after FETCH_SPEC, commit a changed template to the branch; the stored content is the one at the run commit
}
@Test void over200Files_failsTemplateLimit() { /* 201 matching paths → run FAILED, code TEMPLATE_LIMIT, message "more than 200 template files under .emitkit/templates" */ }
@Test void over1MbTotal_failsTemplateLimit_andStopsReading() {
  // three 600 KB files → FAILED TEMPLATE_LIMIT "template files exceed 1 MB";
  // a counting VcsClient wrapper shows getFile was called for the spec + at most 2 template paths (third never read)
}
@Test void exactly200Files_and1MiB_isAccepted() { /* 200 files whose bytes sum to exactly 1_048_576 → Continue */ }
@Test void overridesSurviveParse() {
  // after PARSE_SPEC succeeds (content dropped), ctx.output(FETCH_SPEC, FetchOutput.class).templateOverrides() is still the map
  // and a PARSE_SPEC failure (invalid spec) keeps it too
}
@Test void twoArgFetchOutput_hasEmptyTemplateMap() { /* new FetchOutput("sha", "x").templateOverrides() is Map.of(); a null map reads as Map.of() */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*WRK03FetchParseTest'`

- [ ] **Step 3: Implement**
  - `FetchOutput`: add the component, the null-to-empty compact constructor and the two-argument constructor from Interfaces.
  - `FetchSpecStep`: add a `FeatureFlags` constructor argument (`dev.emitkit.domain.FeatureFlags`, FLAG-01). After the spec is read, `if (flags.isEnabled(FeatureFlag.TEMPLATE_OVERRIDES, ctx.project().getOrgId()))`: `vcs.listBlobShas(repo, commitSha, TemplateOverrides.ROOT)`, keep paths where `TemplateOverrides.isOverridePath` is true, sort them, fail on more than 200, read each with `vcs.getFile(repo, path, commitSha)` while adding UTF-8 byte lengths, fail as soon as the total passes 1 048 576. A `VcsNotFoundException` on a listed path fails with `SPEC_NOT_FOUND` and message `"template vanished: " + path`. Put both counts in constants next to `MAX_SPEC_BYTES`.
  - `ParseSpecStep`: the two places that write `Map.of("commitSha", commitSha)` (`trimFetchOutput` and `storeAndPoint`) write `Map.of("commitSha", commitSha, "templateOverrides", fetched.templateOverrides())` instead; thread the map through their parameters. The crash-recovery branch (`fetched.content() == null`) already has it.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): fetch .emitkit/templates at the run commit behind TEMPLATE_OVERRIDES"`

### Task 3: Pass overrides into generators, store the summary, save lint results

- [ ] **Step 1: Write the failing test** (add to `@Nested WRK06RunGenerators` in `WRK01PipelineRunnerTest`; it has `behaviour`, `contexts`, `configure(...)`, `runner()`, `reload()`. Add a helper `withFetchOutput(Map<String,String> templates)` that writes `StepOutputs.with(run.getStepOutputs(), FETCH_SPEC, new FetchOutput("sha", null, templates))` to the run row, and a `LintResultRepository lintResults` field)

```java
@Test void noFetchOutput_generatorsReceiveNone() {
  // the group's default setup has no FETCH_SPEC output → ctx.templateOverrides() == TemplateOverrides.NONE, run succeeds,
  // reload().getStepOutputs() has no "templateOverrides" entry for RUN_GENERATORS (Output.templateOverrides() null)
}
@Test void flagOffEmptyMap_generatorsReceiveNone() { /* FetchOutput with Map.of() → NONE */ }
@Test void overridesReachGeneratorsAndSummaryIsStored() {
  // CLI configured; templates {".emitkit/templates/cli/index.ts.mustache": "{{! emitkit-contract: 1 }}\nX"};
  // the test's CLI generator double keeps the default templateContractVersion() 1 and templateName() "cli"
  // → contexts.getFirst().templateOverrides().sourceOf("cli","index.ts") present;
  //   RUN_GENERATORS output .templateOverrides().overrides() == [summary("cli","index.ts", path, 1, outdated=false)]; findings empty;
  //   lintResults.findByRunId(runId) has no template-contract-outdated row
}
@Test void outdatedOverride_savesWarningLintResult() {
  // template declares contract 0, generator is at 1 → finding {ruleId "template-contract-outdated", severity "WARNING", path},
  // summary outdated=true; exactly one LintResult row: ruleId, Severity.WARNING, jsonPath = the override path, message contains "contract 0"
}
@Test void noMarker_savesWarningWithoutLine() { /* override without marker → finding.line() null, message "declares no emitkit-contract version" */ }
@Test void overrideForUnselectedGenerator_isIgnoredAndRaisesNoFinding() { /* templates for "mcp" while only CLI is selected → summary lists it, outdated=false, no LintResult */ }
@Test void retriedStep_doesNotDuplicateLintResultsAndKeepsLintSpecRows() {
  // pre-insert one LINT_SPEC row (ruleId "info-contact") for the run; run RUN_GENERATORS twice (second after resetting current step)
  // → exactly one template-contract-outdated row and the "info-contact" row is still there
}
@Test void terminalRun_parksWithoutWritingLintResults() { /* run set CANCELLED before the save → Park, no rows */ }
```

The TEMPLATE_LIMIT run failure is pinned by GEN-30's `templateLimit_failsRunWithTemplateLimitCode` in the same group; do not repeat it.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.pipeline.WRK01PipelineRunnerTest'`

- [ ] **Step 3: Implement** in `RunGeneratorsStep`:
  - Constructor gains `GenerationRunRepository runs`, `LintResultRepository lintResults`, `PlatformTransactionManager transactionManager` (a `TransactionTemplate` field, as in `LintSpecStep`). Update the `new RunGeneratorsStep(...)` call in `WRK01PipelineRunnerTest` (~line 738).
  - Overrides: `ctx.output(FETCH_SPEC, FetchOutput.class).map(FetchOutput::templateOverrides).filter(m -> !m.isEmpty()).map(TemplateOverrides::fromRepoFiles).orElse(TemplateOverrides.NONE)`.
  - Context: `new GeneratorContext(config.getOutputDir(), run.getSdkVersion(), names(...), config.getSdkLanguages(), ai).withTemplateOverrides(overrides)`.
  - After generation, for each selected generator `g = registry.get(id)`: `overrides.contractFindings(g.templateName(), g.templateContractVersion())` gives the findings. The summary lists every override (selected generator or not); `outdated` is true when the override's path appears in a finding.
  - Save the findings as described under *Run lint results* (delete by rule, save, Park on a terminal run).
  - `Output` gains `templateOverrides`: the summary when `overrides.entries()` is not empty, else null. Keep the two-argument constructor.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): generators get template overrides; run stores summary and lint results"`

### Task 4: The v1 generators render through the resolver

- [ ] **Step 1: Write the failing test.** One class per generator module, each with the same two cases: an override of one template changes the matching output file, and an override for another generator's folder changes nothing. The existing golden tests in each module (`matchesGolden` and the others, which build their context with the five-argument constructor) are the proof that output without overrides is byte-identical; do not add golden copies.

| Module | Test class | Override file (under `.emitkit/templates/`) | Output file asserted |
|---|---|---|---|
| typescript-sdk | `TypescriptSdkOverridesTest` | `typescript-sdk/README.md.mustache` | `.emitkit/sdk/typescript/README.md` |
| python-sdk | `PythonSdkOverridesTest` | `python-sdk/README.md.mustache` | `.emitkit/sdk/python/README.md` |
| java-sdk | `JavaSdkOverridesTest` | `java-sdk/README.md.mustache` | `.emitkit/sdk/java/README.md` |
| cli | `CliOverridesTest` | `cli/README.md.mustache` | `.emitkit/cli/README.md` |
| mcp | `McpOverridesTest` | `mcp/README.md.mustache` | `.emitkit/mcp/README.md` |
| docs | `DocsOverridesTest` | `docs/examples/curl.mustache` (nested name) and `docs/index.md.mustache` | `.emitkit/docs/v1.2.3/pets.md` contains the curl override; `.../index.md` equals the index override |
| workflows | `WorkflowsOverridesTest` | `workflows/publish-npm.yml.mustache` | `.github/workflows/emitkit-publish-npm.yml` |

```java
// backend/generators/typescript-sdk/src/test/java/dev/emitkit/gen/typescriptsdk/TypescriptSdkOverridesTest.java
class TypescriptSdkOverridesTest {
  private final TypeScriptSdkGenerator generator = new TypeScriptSdkGenerator();

  @Test void overrideReplacesBuiltInTemplate() {
    var overrides = TemplateOverrides.fromRepoFiles(Map.of(
        ".emitkit/templates/typescript-sdk/README.md.mustache", "CUSTOM {{title}}\n"));
    var files = generator.generate(FixtureSpecs.load("petstore"), ctx().withTemplateOverrides(overrides));
    assertThat(file(files, ".emitkit/sdk/typescript/README.md").content()).startsWith("CUSTOM ");
    // other templates untouched: package.json equals the one generated without overrides
    var plain = generator.generate(FixtureSpecs.load("petstore"), ctx());
    assertThat(file(files, ".emitkit/sdk/typescript/package.json"))
        .isEqualTo(file(plain, ".emitkit/sdk/typescript/package.json"));
  }
  @Test void overrideForAnotherGenerator_changesNothing() {
    var other = TemplateOverrides.fromRepoFiles(Map.of(".emitkit/templates/python-sdk/README.md.mustache", "X\n"));
    assertThat(generator.generate(FixtureSpecs.load("petstore"), ctx().withTemplateOverrides(other)))
        .isEqualTo(generator.generate(FixtureSpecs.load("petstore"), ctx()));
  }
}
```

  `ctx()` is the module test's existing private helper, and `file(files, path)` is a two-line local helper returning the `GeneratedFile` with that path (fails if absent). The templates use the variables each generator already documents (`{{title}}` exists in the TypeScript README template; for the others use a literal body such as `CUSTOM\n` so the test does not depend on variable names). `GeneratedFile` is a record, so `isEqualTo` on the lists compares path, content and kind.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:typescript-sdk:test --tests '*TypescriptSdkOverridesTest'` (and the same for the six other modules)

- [ ] **Step 3: Implement** the migration rule in each of the seven generators and the helpers listed under Files. An override with a template name the generator never renders is not an error; it is unused.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:core:test :generators:typescript-sdk:test :generators:python-sdk:test :generators:java-sdk:test :generators:cli:test :generators:mcp:test :generators:docs:test :generators:workflows:test :generators:compile-tests:compileTestJava :worker-app:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): v1 generators render through the template resolver"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-31`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Every v1 golden passes unchanged.
- [ ] The feature is off by default behind `TEMPLATE_OVERRIDES`. With it off, the run fetches nothing extra and output is identical to v1.
- [ ] PR description lists what this ticket **Produces** (the three output records, the `FetchOutput` and `Output` fields, the lint result shape) so [GEN-33](GEN-33-template-overrides-list.md) can start.
