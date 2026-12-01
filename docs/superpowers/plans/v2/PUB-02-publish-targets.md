# PUB-02 · Publish targets API + workflow mutual exclusion

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a project publish a generator directly to its registry per spec source, and stop the Workflows generator from emitting the matching CI publish workflow.

**Lane:** API · **Depends on:** [PUB-01](PUB-01-publish-schema-credentials.md), [SRC-01](SRC-01-spec-sources-schema.md), [CFG-01](CFG-01-config-v2-generators.md) · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/pub-02`

**Spec:** v2 §6.4 (targets, mutual exclusion), §9 (`/projects/{id}/publish-targets`) · **Flag:** `DIRECT_PUBLISH`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/publishing/PublishTargetController.java`, `PublishTargetService.java`, `PublishTargetRequest.java`, `PublishTargetResponse.java`
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/GeneratorOptions.java` (CFG-01's record gains `directPublishGenerators`; `GeneratorContext` itself is not touched)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/ProjectPublishTargetRepository.java` (`findBySpecSourceIdAndEnabledTrue`) and `PublishJobRecordRepository.java` (`existsByTargetId`)
- Modify: `backend/generators/workflows/src/main/java/dev/emitkit/gen/workflows/WorkflowsGenerator.java` (skip direct-published targets)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/RunGeneratorsStep.java` (pass the enabled targets of the run's spec source through `GeneratorOptions`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/publishing/PUB02TargetsIT.java`, `backend/generators/workflows/src/test/java/dev/emitkit/gen/workflows/WorkflowsGeneratorTest.java` (new golden cases), `backend/generators/core/src/test/java/dev/emitkit/gen/core/GeneratorContextOptionsTest.java` (one case, CFG-01's class), `backend/worker-app/src/test/java/dev/emitkit/worker/steps/RunGeneratorsStepDirectPublishTest.java`
- Test resources: `backend/generators/workflows/src/test/resources/golden/direct-publish-typescript/` (expected output without `emitkit-publish-npm.yml`)

## Interfaces

- **Consumes:** `ProjectPublishTarget`, `ProjectPublishTargetRepository`, `PublishCredential`, `PublishGenerator`, `PublishRegistry` (PUB-01); `SpecSourceRepository` (SRC-01); `Permission.CONFIG_EDIT`; `FeatureFlag.DIRECT_PUBLISH`, `@RequiresFlag` (the `{id}` project variable already resolves the org in `FlagOrgResolver`); from CFG-01: `GeneratorOptions(docsSiteBasePath, generateTests)`, `GeneratorOptions.DEFAULTS`, `GeneratorContext.options()` and `withOptions(...)`, and `RunGeneratorsStep`'s `new GeneratorOptions(...)` expression.
- **Produces:**
  - **Endpoints** (`DIRECT_PUBLISH` flag, `CONFIG_EDIT`):
    - `GET /api/v1/projects/{id}/publish-targets` → 200 `{"targets":[TargetJson]}`
    - `PUT /api/v1/projects/{id}/publish-targets` body `{"targets":[{"specSourceId","generator","credentialId","mode","enabled"}]}` → 200 `{"targets":[…]}`. Full replace: rows are matched on `(specSourceId, generator)` and keep their id. Rows missing from the body are deleted.
    - `TargetJson` = `{"id","specSourceId","generator":"TYPESCRIPT","registry":"NPM","credentialId","mode":"ON_MERGE","enabled":true}`.
  - **Validation** (400 `VALIDATION_FAILED` unless noted):
    - `specSourceId` must belong to the project (`SpecSourceRepository.findById` and the source's `projectId` equals the path id), otherwise 404 `NOT_FOUND`. The database also enforces that the source exists (PUB-01's foreign key).
    - `credentialId` must belong to the project's org, and its registry must equal `generator.registry()`.
    - Duplicate `(specSourceId, generator)` in one request → 400.
    - `mode` ∈ `ON_MERGE|MANUAL`; `generator` ∈ `TYPESCRIPT|PYTHON|JAVA|KOTLIN`.
    - Removing a target: a row missing from the body is deleted when it has no publish jobs; when it has jobs (the foreign key from `publish_jobs` cascades, so deleting would erase the version's publish history) it is kept with `enabled = false` instead and still returned. Adding the same `(specSourceId, generator)` later reuses that row and its id.
    - The whole replace runs in one transaction; the project row is locked with `ProjectRepository.findByIdForUpdate` (or the project's config row, whichever v1 uses for settings writes) so two concurrent PUTs cannot interleave.
  - **GeneratorOptions:** `GeneratorOptions(@Nullable String docsSiteBasePath, boolean generateTests, Set<GeneratorId> directPublishGenerators)`. The compact constructor copies the set (`Set.copyOf`, null rejected). The two-argument constructor CFG-01 tests use stays and passes `Set.of()`, and `GeneratorOptions.DEFAULTS` has an empty set. No `GeneratorContext` component or constructor changes: generators read `ctx.options().directPublishGenerators()`.
  - **Mapping for mutual exclusion** (`TYPESCRIPT→TS_SDK`, `PYTHON→PY_SDK`, `JAVA→JAVA_SDK`). `KOTLIN` maps to nothing because v1 has no Kotlin workflow file.
  - **Workflows:** a target whose generator is in `directPublishGenerators` is not emitted. Other workflow files are unchanged.
  - **Run wiring:** `RunGeneratorsStep` passes the third `GeneratorOptions` argument: the `GeneratorId`s of the enabled targets of `run.getSpecSourceId()` (any mode: an enabled `MANUAL` target also owns publishing). A run without a source id (rollout window, before SRC-04) gets an empty set. The set is empty when `DIRECT_PUBLISH` is off for the org (`FeatureFlags.isEnabled`), so turning the flag off restores the workflow files.

## Tasks

### Task 1: GeneratorContext field + Workflows exclusion (golden)

- [ ] **Step 1: Write the failing test**

```java
@Test void directPublishTypescript_omitsNpmWorkflowOnly() {
  // ctx = five-arg GeneratorContext(...).withOptions(new GeneratorOptions(null, false, Set.of(GeneratorId.TS_SDK))), sdkLanguages [typescript, python, java]
  // expects golden/direct-publish-typescript: publish-pypi.yml and publish-maven.yml only
}
@Test void directPublishNone_emitsAllWorkflows() { }        // existing golden unchanged
@Test void directPublishJava_omitsMavenWorkflow() { }
@Test void directPublishKotlinOnly_changesNothing() { }     // no v1 Kotlin workflow exists
// GeneratorContextOptionsTest (CFG-01's class)
@Test void twoArgOptions_haveNoDirectPublishGenerators() { } // new GeneratorOptions("/p/", true).directPublishGenerators() is empty; DEFAULTS too
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:workflows:test --tests '*WorkflowsGeneratorTest*'`

- [ ] **Step 3: Implement**
  - `GeneratorOptions`: add the third component and the two-argument constructor (see Interfaces).
  - `WorkflowsGenerator.Target` gains a `GeneratorId generator` field. Skip the target when `ctx.options().directPublishGenerators().contains(target.generator())`. A language requested in `sdkLanguages` whose target is skipped still gets its SDK; only the workflow file is omitted.

- [ ] **Step 4: Run it — expect PASS** (same command). Existing golden files must not change.

- [ ] **Step 5: Commit** — `git commit -m "feat(gen): skip publish workflows for direct-published generators"`

### Task 2: Publish targets API

- [ ] **Step 1: Write the failing test** (`PUB02TargetsIT`)

```java
@Test void putTargets_createsThenReplaces_keepsIdForSameKey() { }
@Test void putTargets_deletesRowsMissingFromBody() { }
@Test void credentialRegistryMismatch_400() { }   // TYPESCRIPT with a PYPI credential
@Test void credentialOfOtherOrg_400() { }
@Test void specSourceOfOtherProject_404() { }
@Test void duplicateGeneratorInBody_400() { }
@Test void removingTargetWithJobs_disablesInsteadOfDeleting() { }   // job history kept; GET shows enabled=false
@Test void removingTargetWithoutJobs_deletesRow() { }
@Test void sameSourceAndGenerator_reAddedAfterDisable_reusesId() { }
@Test void credentialIdUnknown_400() { }
@Test void projectOfAnotherOrg_404() { }
@Test void getTargets_returnsRegistryField() { }
@Test void memberWithoutConfigEdit_403() { }
@Test void flagOff_404() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.publishing.PUB02TargetsIT'`

- [ ] **Step 3: Implement**
  - `PublishTargetService.replace(projectId, request)`: load current rows, validate, then update, insert and delete in one transaction. Use `ProjectAccess.require(projectId, Permission.CONFIG_EDIT)` for both routes (GET needs `PROJECT_VIEW`). The controller class carries `@RequiresFlag(FeatureFlag.DIRECT_PUBLISH)`; tests use `@Import(FlagTestSupport.class)` and `FlagSwitch`.
  - Check spec-source ownership with `SpecSourceRepository` (SRC-01); the foreign key from PUB-01 is the backstop.
  - Controller follows `ProjectConfig` controllers. Route ≤ 150 lines.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(api): publish targets per spec source and generator"`

### Task 3: Pass enabled targets into the run

- [ ] **Step 1: Write the failing test**

```java
@Test void enabledTargetForSource_passedAsDirectPublish() { }
@Test void disabledTarget_notPassed() { }
@Test void runWithoutSpecSourceId_passesEmptySet() { }
@Test void flagOffForOrg_passesEmptySet() { }
@Test void otherSourcesTargets_notPassed() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*RunGeneratorsStepDirectPublishTest*'`

- [ ] **Step 3: Implement**
  - In `RunGeneratorsStep`, where CFG-01 builds `new GeneratorOptions(...)`, load `ProjectPublishTargetRepository.findBySpecSourceIdAndEnabledTrue(run.getSpecSourceId())` (only when `DIRECT_PUBLISH` is on for `project.getOrgId()`), map each row's `PublishGenerator` to its `GeneratorId` with the table in Interfaces (KOTLIN contributes nothing), and pass the set as the third argument. The step already holds `FeatureFlags` after CFG-01 (it was added there); this ticket only reads it.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): pass direct-publish targets to the workflows generator"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The existing workflows golden files are unchanged.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
- [ ] PR description notes that a workflow file already committed to the repo is not deleted by the generator. Removing stale files is the output-sync job's concern, not this ticket's.
