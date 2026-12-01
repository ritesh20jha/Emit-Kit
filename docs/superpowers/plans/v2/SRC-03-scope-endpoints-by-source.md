# SRC-03 · Scope spec, lint, diff, runs and versions endpoints by source

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the existing spec, snapshot, diff, run and version endpoints take `?specSource={sid}`, and make runs carry their source, so one run covers exactly one spec source. With only the `default` source, every response stays identical to v1.

**Lane:** API · **Depends on:** [SRC-01](SRC-01-spec-sources-schema.md) · **Size budget:** ~800 changed lines (hard limit 1000) · **Branch:** `ticket/src-03`

**Spec:** v2 §3 (Data model), §9 (`?specSource=` row) · **Flag:** none. Every endpoint falls back to the `default` source, and only SRC-02 (behind `MULTI_SPEC`) can create another one. The v1 regression tests pin the default-only behaviour.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecSourceResolver.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectSpecController.java` (`?specSource` on GET and PUT)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecService.java` (path and read-only check per source; `startRun` takes the source)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/spec/SpecHistoryController.java`, `SpecHistoryService.java` (`?specSource` on snapshots and diff)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunController.java` (`?specSource` on list; `specSourceId` in the start body)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunService.java` (`create(SpecSource, …)`, `list(…, specSourceId, …)`, `rerun` keeps the parent's source)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/TriggerRunRequest.java` (optional `specSourceId`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/VersionsController.java`, `VersionService.java` (`?specSource`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/JobPublisher.java` (`publishAfterCommit(runId, specSourceId)`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/PushHandler.java` (compile fix only: `runs.create(specSources.findDefault(project.getId()).orElseThrow(), RunTrigger.WEBHOOK, false, null, null)`; SRC-05 replaces this with the fan-out)
- Modify: `backend/common/src/main/java/dev/emitkit/common/messaging/GenerationJob.java` (third component `specSourceId`, nullable)
- Modify: `backend/common/src/main/java/dev/emitkit/common/error/ErrorCode.java` (add `SPEC_READ_ONLY(409)`)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunRepository.java` (source filter on the list queries)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/SpecSnapshotRepository.java` (`findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/projects/SRC03SpecSourceScopeIT.java`
- Test: update `backend/api-app/src/test/java/dev/emitkit/api/runs/JobPublisherTest.java` for the new signature, and the four `runs.create(projectId, ...)` calls in `RUN01RunsIT` (lines ~208, 224, 234, 396) to pass the project's default source (`specSources.findDefault(projectId).orElseThrow()`)
- Contract: regenerate `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts` (`scripts/export-openapi.sh`)

## Interfaces

- **Consumes** (from SRC-01): `SpecSource`, `SpecSourceRepository.findById`, `findDefault(projectId)`, `SpecSource.isDefault()`; `GenerationRun.setSpecSourceId`; `SpecSnapshot`/`SdkVersion` finders `findBySpecSourceIdAndContentHash`, `findBySpecSourceIdOrderByCreatedAtDesc`, `findTop100BySpecSourceIdOrderByCreatedAtDescIdDesc`, `findBySpecSourceIdOrderByCreatedAtDesc`.
- **Produces:**
  - `SpecSourceResolver` (package `dev.emitkit.api.projects`), a `@Component`:
    - `SpecSource resolve(String projectId, @Nullable String specSourceId, Permission permission)`. It runs `projectAccess.require(projectId, permission)`, then returns the default source when `specSourceId` is null or blank, or else the source with that id. A source with an unknown id, or one whose `projectId` differs, throws `AppException(NOT_FOUND, "spec source not found")`. The 404 does not tell an unknown id from a foreign one.
  - `SpecSnapshotRepository.Optional<SpecSnapshot> findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId)`: the newest snapshot of a source. Used by the read of a `URL` source.
  - `RunService`:
    - `GenerationRun create(SpecSource source, RunTrigger trigger, boolean dryRun, @Nullable String userId, @Nullable String parentRunId)`. Sets `projectId` from `source.getProjectId()`, sets `specSourceId` from `source.getId()`, and publishes `publishAfterCommit(run.getId(), source.getId())`.
    - `Page<RunSummary> list(String projectId, String specSourceId, @Nullable RunStatus status, @Nullable RunTrigger trigger, @Nullable String cursor, @Nullable Integer limit)`. The REST layer always passes a resolved id, so the service requires a non-null `specSourceId`.
    - `rerun(sourceRunId, userId)` creates the new run on the parent's source (`specSources.findById(parent.getSpecSourceId())`).
  - `TriggerRunRequest(boolean dryRun, @Nullable String specSourceId)`. `specSourceId` is the source's ULID, not its slug. The SPA maps slug to id from `GET /projects/{id}/spec-sources` (SRC-02).
  - `GenerationJob(String runId, int attempt, @Nullable String specSourceId)`, with a 2-argument constructor `GenerationJob(runId, attempt)` that passes `null`. The worker resolves the source from the run row, which is authoritative; the message field is for logs.
  - `ErrorCode.SPEC_READ_ONLY(409)`.
  - Endpoints:

| Method & path | Change | Permission |
|---|---|---|
| `GET /api/v1/projects/{id}/spec?specSource=` | Read the file of that source. A `URL` source returns its newest snapshot's raw content; `sha` is that snapshot's `content_hash`. 404 `SPEC_NOT_FOUND` if the source has no snapshot | `SPEC_VIEW` |
| `PUT /api/v1/projects/{id}/spec?specSource=` | Writes to that source's `spec_path`. A `URL` source returns 409 `SPEC_READ_ONLY` before any VCS call | `SPEC_EDIT` (+ `RUN_TRIGGER` when `generate`) |
| `GET /api/v1/projects/{id}/spec/snapshots?specSource=` | Newest 100 snapshots of the source | `SPEC_VIEW` |
| `GET /api/v1/projects/{id}/spec/diff?from&to&specSource=` | A snapshot that belongs to another source is 404 | `SPEC_VIEW` |
| `GET /api/v1/projects/{id}/runs?specSource=` | Keyset page of runs of the source | `RUN_VIEW` |
| `POST /api/v1/projects/{id}/runs` | Body `specSourceId` optional, default source when absent | `RUN_TRIGGER` |
| `GET /api/v1/projects/{id}/versions?specSource=` | Versions of the source | `RUN_VIEW` |

  - `POST /api/v1/lint` takes the spec content in its body and has no project. It is **not** changed.

## Tasks

### Task 1: Resolver, spec read and write per source

- [ ] **Step 1: Write the failing test** (`SRC03SpecSourceScopeIT`)

```java
@Test void defaultSource_missingParam_specGetAndPutMatchV1() {
  // project with only the default source (spec_path "openapi.yaml"); GET /spec and PUT /spec with no param
  // -> same body shape and same file path "openapi.yaml" as PRJ05SpecIT expects
}
@Test void specGet_withSpecSourceParam_readsThatSourcesPath() {
  // second REPO_FILE source slug "billing", spec_path "specs/billing.yaml"
  // GET /spec?specSource={billingId} reads "specs/billing.yaml"
}
@Test void specPut_onUrlSource_returns409SpecReadOnly() {
  // URL source; PUT /spec?specSource={id} -> 409, body code "SPEC_READ_ONLY"; no VCS call made
}
@Test void unknownSpecSource_returns404() { }
@Test void foreignSpecSource_returns404_sameAsUnknown() {
  // source id of project B requested under project A -> 404 with the same body as unknown
}
@Test void viewerRole_getSpec_ok_putSpec_403() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SRC03*'`

- [ ] **Step 3: Implement**
  - `SpecSourceResolver` as in *Produces*.
  - `ProjectSpecController`: add `@RequestParam(name = "specSource", required = false) @Nullable String specSource` to GET and PUT, and pass it to `SpecService`.
  - `SpecService.get(projectId, specSource)`:
    1. `SpecSource source = resolver.resolve(projectId, specSource, Permission.SPEC_VIEW)`.
    2. `REPO_FILE`: read `source.getSpecPath()`, and `formatOf(source.getSpecPath())`.
    3. `URL`: newest snapshot of the source; if none, `SPEC_NOT_FOUND`.
  - `SpecService.save(projectId, request, userId, specSource)`:
    1. `resolver.resolve(projectId, specSource, SPEC_EDIT)`.
    2. If `kind == URL`, throw `AppException(SPEC_READ_ONLY, "this spec source is read-only")`.
    3. Otherwise keep the v1 order: `RUN_TRIGGER` check when `generate`, size check, `putFile(repo, source.getSpecPath(), …)`, and `startRun(source, userId, …)`.
  - Replace `project.getSpecPath()` in `SpecService` with the source's path everywhere. `readSpec` takes the path as a parameter.
  - Add `SPEC_READ_ONLY(409)` to `ErrorCode`. `ErrorCodeTest` does not pin the list of codes, so it needs no change; add `specReadOnlyIs409` to it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SRC03*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): spec read and write per source, SPEC_READ_ONLY"`

### Task 2: Snapshots and diff per source

- [ ] **Step 1: Write the failing test**

```java
@Test void snapshots_listOnlyThatSourcesSnapshots() {
  // snapshot S1 in default, S2 in "billing" -> ?specSource=billing returns [S2]; default returns [S1]
}
@Test void diff_acrossSources_returns404() {
  // from = default's snapshot, to = billing's snapshot, on ?specSource=billing -> 404 NOT_FOUND
}
@Test void diff_withinSource_returnsDiff() { }
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - `SpecHistoryController`: `@RequestParam(name="specSource", required=false) @Nullable String` on `listSnapshots` and `diffSpec`.
  - `SpecHistoryService.listSnapshots(projectId, specSource)` uses `findTop100BySpecSourceIdOrderByCreatedAtDescIdDesc(source.getId())`.
  - `SpecHistoryService.diff(projectId, specSource, fromId, toId)`: the `model()` lookup adds `s.getSpecSourceId().equals(source.getId())` to the existing project filter.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): snapshots and diff scoped by spec source"`

### Task 3: Runs carry a source; list, start, rerun and versions by source

- [ ] **Step 1: Write the failing test**

```java
@Test void startRun_withoutSpecSourceId_recordsDefaultSource() {
  // POST /runs {"dryRun": false} -> run row spec_source_id == default id
}
@Test void startRun_withSpecSourceId_recordsThatSource() {
  // POST /runs {"dryRun": false, "specSourceId": "<billing id>"} -> run.spec_source_id == billing id
  // and the queued GenerationJob carries specSourceId == billing id
}
@Test void startRun_withForeignSpecSourceId_returns404() { }
@Test void runsList_withSpecSource_filtersBySource() {
  // 2 runs in default, 1 in billing -> ?specSource=billing returns 1; no param returns 2
}
@Test void versions_withSpecSource_filtersBySource() {
  // "1.0.0" in default, "2.0.0" in billing (same version string allowed in both) -> per-source lists
}
@Test void rerun_keepsParentSource() {
  // rerun a billing run -> new run.spec_source_id == billing id, trigger RERUN
}
@Test void approvalDecision_requeuesWithRunsOwnSource() { }
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - `GenerationRunRepository`: add `and r.specSourceId = :specSourceId` to both JPQL queries behind `findFirstPageByProjectId` and `findPageAfter`, with the matching `@Param`. Update the default methods that call them. The default methods keep their current signatures and gain a `String specSourceId` parameter.
  - `RunService.create(SpecSource source, …)` replaces the `create(String projectId, …)` signature. Its callers: `RunController.startRun`, `SpecService.startRun`, `PushHandler` (SRC-05 changes it again), `rerun`.
  - `RunService.list(projectId, specSourceId, status, trigger, cursor, limit)`.
  - `RunService.decideApproval` publishes with `run.getSpecSourceId()`.
  - `JobPublisher.publishAfterCommit(runId, specSourceId)` builds `new GenerationJob(runId, 0, specSourceId)`. `JobPublisherTest` updates to the new signature.
  - `TriggerRunRequest`: add `@Nullable String specSourceId`. `RunController.startRun` resolves with `resolver.resolve(id, request.specSourceId(), RUN_TRIGGER)`, which also does the permission check.
  - `RunController.listRuns`: `@RequestParam(name="specSource", required=false)`. Resolve with `RUN_VIEW`. Pass the id to `runs.list`.
  - `VersionService.list(projectId, specSourceId)` uses `findBySpecSourceIdOrderByCreatedAtDesc`. `VersionsController` gets the same `?specSource` param and resolves with `RUN_VIEW`.
  - `RunService.rerun` loads the parent's `SpecSource` by `source.getSpecSourceId()` and passes it to `create`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): runs and versions carry and filter by spec source"`

### Task 4: Contract export

- [ ] **Step 1: Write the failing check**: `scripts/export-openapi.sh && git diff --exit-code -- frontend/openapi.json frontend/src/lib/api/generated/` must fail before the regenerated files are committed.
- [ ] **Step 2: Run it — expect FAIL**
- [ ] **Step 3: Implement**: run `scripts/export-openapi.sh`, regenerate the TypeScript client, commit both.
- [ ] **Step 4: Run it — expect PASS**: the diff check is empty.
- [ ] **Step 5: Commit**: `git commit -m "chore(api): export OpenAPI for spec-source scoped endpoints"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the full v1 suite. Every existing test still passes with only the default source.
- [ ] Regression: `RUN01RunsIT`, `RUN04FilesIT`, `PRJ05SpecIT`, `PRJ06LintDiffIT`, `HOOK02PushMergeIT` pass unchanged apart from the `JobPublisher` and `create` call-site updates.
- [ ] Unknown or foreign source ids return 404 on every endpoint above.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
