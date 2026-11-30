# PUB-02 · Publish targets API + workflow mutual exclusion

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a project publish a generator directly to its registry per spec source, and stop the Workflows generator from emitting the matching CI publish workflow.

**Lane:** API · **Depends on:** [PUB-01](PUB-01-publish-schema-credentials.md), [SRC-01](SRC-01-spec-sources-schema.md) · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/pub-02`

**Spec:** v2 §6.4 (targets, mutual exclusion), §9 (`/projects/{id}/publish-targets`) · **Flag:** `DIRECT_PUBLISH`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/publishing/PublishTargetController.java`, `PublishTargetService.java`, `PublishTargetRequest.java`, `PublishTargetResponse.java`
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/GeneratorContext.java` (add `directPublishGenerators`)
- Modify: `backend/generators/workflows/src/main/java/dev/emitkit/gen/workflows/WorkflowsGenerator.java` (skip direct-published targets)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/RunGeneratorsStep.java` (pass the enabled targets of the run's spec source)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/publishing/PUB02TargetsIT.java`, `backend/generators/workflows/src/test/java/dev/emitkit/gen/workflows/WorkflowsGeneratorTest.java` (new golden cases), `backend/worker-app/src/test/java/dev/emitkit/worker/steps/RunGeneratorsStepDirectPublishTest.java`
- Test resources: `backend/generators/workflows/src/test/resources/golden/direct-publish-typescript/` (expected output without `emitkit-publish-npm.yml`)

## Interfaces

- **Consumes:** `ProjectPublishTarget`, `ProjectPublishTargetRepository`, `PublishCredential`, `PublishGenerator`, `PublishRegistry` (PUB-01); `spec_sources` (SRC-01); `Permission.CONFIG_EDIT`; `FeatureFlag.DIRECT_PUBLISH`.
- **Produces:**
  - **Endpoints** (`DIRECT_PUBLISH` flag, `CONFIG_EDIT`):
    - `GET /api/v1/projects/{id}/publish-targets` → 200 `{"targets":[TargetJson]}`
    - `PUT /api/v1/projects/{id}/publish-targets` body `{"targets":[{"specSourceId","generator","credentialId","mode","enabled"}]}` → 200 `{"targets":[…]}`. Full replace: rows are matched on `(specSourceId, generator)` and keep their id. Rows missing from the body are deleted.
    - `TargetJson` = `{"id","specSourceId","generator":"TYPESCRIPT","registry":"NPM","credentialId","mode":"ON_MERGE","enabled":true}`.
  - **Validation** (400 `VALIDATION_FAILED` unless noted):
    - `specSourceId` must belong to the project, otherwise 404 `NOT_FOUND`.
    - `credentialId` must belong to the project's org, and its registry must equal `generator.registry()`.
    - Duplicate `(specSourceId, generator)` in one request → 400.
    - `mode` ∈ `ON_MERGE|MANUAL`; `generator` ∈ `TYPESCRIPT|PYTHON|JAVA|KOTLIN`.
  - **GeneratorContext:** new component `Set<GeneratorId> directPublishGenerators` (last component). A five-argument constructor keeps the 14 existing call sites compiling and defaults it to `Set.of()`.
  - **Mapping for mutual exclusion** (`TYPESCRIPT→TS_SDK`, `PYTHON→PY_SDK`, `JAVA→JAVA_SDK`). `KOTLIN` maps to nothing because v1 has no Kotlin workflow file.
  - **Workflows:** a target whose generator is in `directPublishGenerators` is not emitted. Other workflow files are unchanged.
  - **Run wiring:** `RunGeneratorsStep` sets `directPublishGenerators` from the enabled targets for the run's spec source (`generation_runs.spec_source_id`, or `default` when absent).

## Tasks

### Task 1: GeneratorContext field + Workflows exclusion (golden)

- [ ] **Step 1: Write the failing test**

```java
@Test void directPublishTypescript_omitsNpmWorkflowOnly() {
  // ctx with sdkLanguages [typescript, python, java], directPublish {TS_SDK}
  // expects golden/direct-publish-typescript: publish-pypi.yml and publish-maven.yml only
}
@Test void directPublishNone_emitsAllWorkflows() { }        // existing golden unchanged
@Test void directPublishJava_omitsMavenWorkflow() { }
@Test void directPublishKotlinOnly_changesNothing() { }     // no v1 Kotlin workflow exists
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:workflows:test --tests '*WorkflowsGeneratorTest*'`

- [ ] **Step 3: Implement**
  - `GeneratorContext`: add the component, a compact check `directPublishGenerators = Set.copyOf(...)`, and the five-argument constructor.
  - `WorkflowsGenerator.Target` gains a `GeneratorId generator` field. Skip the target when `ctx.directPublishGenerators().contains(target.generator())`.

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
@Test void getTargets_returnsRegistryField() { }
@Test void memberWithoutConfigEdit_403() { }
@Test void flagOff_404() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.publishing.PUB02TargetsIT'`

- [ ] **Step 3: Implement**
  - `PublishTargetService.replace(projectId, request)`: load current rows, validate, then update, insert and delete in one transaction. Use `ProjectAccess` for `CONFIG_EDIT`.
  - Check spec-source ownership with `SpecSourceRepository` (SRC-01). Do not add a foreign key (PUB-01 deliberately left it out).
  - Controller follows `ProjectConfig` controllers. Route ≤ 150 lines.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(api): publish targets per spec source and generator"`

### Task 3: Pass enabled targets into the run

- [ ] **Step 1: Write the failing test**

```java
@Test void enabledTargetForSource_passedAsDirectPublish() { }
@Test void disabledTarget_notPassed() { }
@Test void noSpecSourceOnRun_usesDefaultSource() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*RunGeneratorsStepDirectPublishTest*'`

- [ ] **Step 3: Implement**
  - In `RunGeneratorsStep` (the `new GeneratorContext(` call at line ~87), load `ProjectPublishTargetRepository.findByProjectId(projectId)`, keep rows with `enabled` and the run's source id, map each row's `PublishGenerator` to its `GeneratorId` with the table in Interfaces (KOTLIN contributes nothing), and pass the set as the sixth argument.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): pass direct-publish targets to the workflows generator"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The existing workflows golden files are unchanged.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
- [ ] PR description notes that a workflow file already committed to the repo is not deleted by the generator. Removing stale files is the output-sync job's concern, not this ticket's.
