# PUB-07 · Publish triggers: on merge + manual + job status

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Queue a publish job for each ON_MERGE target when a run's merge creates its tag, let a user queue MANUAL publishes or re-publishes from a version, expose job status and log, and emit `PublishFinished` when a job ends.

**Lane:** API · **Depends on:** [PUB-02](PUB-02-publish-targets.md), [SRC-05](SRC-05-webhooks-per-source.md), [NTF-01](NTF-01-outbox-relay.md) · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/pub-07`

**Spec:** v2 §6.4 (Trigger, Idempotency), §9 (publish endpoints), §7 (`PUBLISH_FAILED` / `PUBLISH_SUCCEEDED` events) · **Flag:** `DIRECT_PUBLISH` (every new endpoint returns 404 when off; the ON_MERGE enqueue does nothing when off)

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Review focus 4 applies here: `duplicateOnMerge_enqueuesOneJobPerTarget`.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/publish/PublishJobService.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/publish/PublishJobPublisher.java` (sends `PublishJob` messages after commit, same pattern as `runs/JobPublisher.java`)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/publish/PublishController.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/publish/PublishJobResponse.java`, `PublishVersionRequest.java`, `PublishStatusResponse.java`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/PublishJobFinisher.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/MergeTagHandler.java` (call `enqueueOnMerge` after tags are created)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/VersionService.java`, `VersionResponse.java` (add `publishes`)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunRepository.java` only if `findByIdForUpdate` is missing (it exists today; do not add a second one)
- Regenerate: `frontend/openapi.json`, `frontend/src/lib/api/generated/schema.d.ts` (via `scripts/export-openapi.sh`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/publish/PUB07PublishTriggersIT.java`, `backend/domain/src/test/java/dev/emitkit/domain/PublishJobFinisherIT.java`

## Interfaces

- **Consumes:**
  - From [PUB-01](PUB-01-publish-schema-credentials.md): tables `publish_jobs` and `publish_credentials`; entity `PublishJobRecord` (fields `runId`, `targetId`, `status`, `registryUrl`, `logRef`, `finishedAt`; all `BaseEntity` ids) with `PublishJobRecordRepository` (`findByRunId` exists; this ticket adds `existsByRunIdAndTargetId` and `findByRunIdIn`); enum `PublishJobStatus` (`QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `SKIPPED`); enum `PublishRegistry` (`NPM`, `PYPI`, `MAVEN_CENTRAL`); enum `PublishGenerator` (`TYPESCRIPT`, `PYTHON`, `JAVA`, `KOTLIN`); message `dev.emitkit.common.messaging.PublishJob(String jobId, int attempt)`, sent to `Queues.PUBLISH_EXCHANGE` with routing key `Queues.PUBLISH_ROUTING_KEY`; permission `PUBLISH_MANAGE`.
  - From [PUB-02](PUB-02-publish-targets.md): the `project_publish_targets` rows, entity `ProjectPublishTarget` (fields `projectId`, `specSourceId`, `generator`, `credentialId`, `mode`, `enabled`) and repository `ProjectPublishTargetRepository` (`findByProjectId` exists). `mode` is `ON_MERGE` or `MANUAL`, as PUB-02 defines it.
  - From [SRC-05](SRC-05-webhooks-per-source.md): `MergeTagHandler` resolves the run's spec source; `GenerationRun.getSpecSourceId()`.
  - From [NTF-01](NTF-01-outbox-relay.md): `dev.emitkit.common.events.PublishFinished` (fields `publishJobId`, `projectId`, `targetId`, `registry`, `status` as `SUCCEEDED|FAILED`, `registryUrl?`, `failureCode?`); `dev.emitkit.domain.DomainEventPublisher.publish(DomainEvent)`, which must run in the caller's transaction.
  - Existing: `GenerationRunRepository.findByIdForUpdate(String)` (pessimistic lock); `SdkVersionRepository`; `ProjectAccess.require(projectId, Permission)`; `FeatureFlags.isEnabled(FeatureFlag, orgId)`; `ArtifactStorage.get(String key)`; `ErrorCode.NOT_FOUND`, `ErrorCode.VALIDATION_FAILED`.
- **Produces:**
  - Enqueue rule (merge path): `PublishJobService.enqueueOnMerge(GenerationRun run)`. Runs only when `FeatureFlags.isEnabled(DIRECT_PUBLISH, orgId)` is true. Locks the run row with `findByIdForUpdate`. For each target where `specSourceId = run.specSourceId`, `enabled = true`, `mode = ON_MERGE`: if no `publish_jobs` row exists for `(runId, targetId)` (any status), insert one with status `QUEUED`. After commit, send one `PublishJob(jobId, 1)` per inserted row. Called by `MergeTagHandler` only when `createTag` created at least one tag (a redelivered merge that finds the tags in place enqueues nothing).
  - Endpoints (all `/api/v1`, all behind `DIRECT_PUBLISH`):

    | Method & path | Permission | Success | Errors |
    |---|---|---|---|
    | `POST /versions/{vid}/publish` | `RUN_TRIGGER` on the version's project | 202 `{"jobs":[PublishJobResponse…]}` | 400 `VALIDATION_FAILED`, 404 `NOT_FOUND` |
    | `GET /publish-jobs/{jid}` | `RUN_VIEW` on the job's project | 200 `PublishJobResponse` | 404 `NOT_FOUND` |
    | `GET /publish-jobs/{jid}/log` | `RUN_VIEW` | 200 `text/plain` (log body from `ArtifactStorage.get(logRef)`) | 404 `NOT_FOUND` when `logRef` is null or the object is missing |

    `{vid}` is `sdk_versions.id`. The `POST` body is `{"targetIds": ["…"]}`; the field may be absent or null.
    - Absent `targetIds`: every enabled target of the version's spec source, both modes (re-publish).
    - A listed id that is not an enabled target of that source: 400 `VALIDATION_FAILED`, nothing written.
    - Per target: a `QUEUED` or `RUNNING` job for `(runId, targetId)` already exists → that job is returned, no new message. Otherwise a new `QUEUED` job is inserted and sent after commit. A `SUCCEEDED`, `FAILED` or `SKIPPED` earlier job does not block a new one (re-publish).
    - The log endpoint is an addition to v2 §9 for the "job log" link in PUB-09.
  - `PublishJobResponse` record:
    ```java
    public record PublishJobResponse(
        String id, String runId, String targetId, String generator, PublishRegistry registry,
        PublishJobStatus status, String registryUrl, Instant createdAt, Instant finishedAt) {}
    ```
    `generator` is the target's generator value as stored by PUB-02. `registryUrl` and `finishedAt` are null until set.
  - `VersionResponse` gains `List<PublishStatusResponse> publishes` (last component). `PublishStatusResponse(PublishRegistry registry, PublishJobStatus status, String jobId, String registryUrl)`: the newest job per registry for that version. Empty list when no job exists. Present with the flag off too (empty), so the schema does not change with the flag.
  - `PublishJobFinisher` (domain, `@Component`): `void finish(String jobId, PublishJobStatus status, String registryUrl, String logRef, String failureCode)`, annotated `@Transactional`. PUB-04's `PublishJobRunner` calls it when a job ends (in place of its own terminal-status write). Rules:
    - Job not found: `AppException(NOT_FOUND)`.
    - Job already `SUCCEEDED`, `FAILED` or `SKIPPED`: return, change nothing, emit nothing (redelivery-safe).
    - Otherwise set `status`, `registryUrl`, `logRef`, `finishedAt = now` (from `InstantSource`).
    - `SUCCEEDED` or `FAILED`: `DomainEventPublisher.publish(new PublishFinished(jobId, projectId, targetId, registry, status.name(), registryUrl, failureCode))` in the same transaction. `SKIPPED`: no event.
  - Dedupe key: one job per `(runId, targetId)` for ON_MERGE. A run is one version, so this is "per version and target".
- **Names:** taken from PUB-01 and PUB-02 as written. Re-check them against those files when this ticket starts.

## Tasks

### Task 1: Enqueue on merge

- [ ] **Step 1: Write the failing test**

```java
// PUB07PublishTriggersIT (extends the existing API integration base; reuses HOOK02 merge fixtures)
@Test void duplicateOnMerge_enqueuesOneJobPerTarget() {
  // Project with one ON_MERGE npm target (enabled) on source "default" and DIRECT_PUBLISH on.
  // Deliver the same merged-PR event twice with different X-GitHub-Delivery ids.
  // Expect: first delivery creates the sdk tag and 1 publish_jobs row (QUEUED, targetId = npm target);
  //         second delivery finds the tag in place: 200 {"status":"ignored","reason":"tag-exists"}; still 1 row.
  //         Exactly 1 PublishJob message published.
}
@Test void mergedEmitkitPr_enqueuesOnMergeTargetsOfThatSourceOnly() { }
@Test void manualTarget_notEnqueuedOnMerge() { }
@Test void disabledTarget_notEnqueued() { }
@Test void targetOfOtherSource_notEnqueued() { }
@Test void flagOff_noJobsCreated() { }
@Test void messageSentOnlyAfterCommit() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*PUB07*'`

- [ ] **Step 3: Implement**
  - `PublishJobService.enqueueOnMerge(GenerationRun run)` as in **Produces**. Read the flag with `FeatureFlags.isEnabled(FeatureFlag.DIRECT_PUBLISH, project.getOrgId())`; load the project with `ProjectRepository.findById(run.getProjectId())`.
  - `PublishJobPublisher` mirrors `runs/JobPublisher.java`: register a transaction synchronization and call `rabbit.convertAndSend(Queues.PUBLISH_EXCHANGE, Queues.PUBLISH_ROUTING_KEY, new PublishJob(jobId, 1))` in `afterCommit`.
  - `MergeTagHandler`: inject `PublishJobService`. In `handle`, after the tag loop, `if (created) publishJobService.enqueueOnMerge(run);`. The return value stays as it is.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*PUB07*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): enqueue publish jobs on merge"`

### Task 2: Manual publish, job read and log

- [ ] **Step 1: Write the failing test**

```java
@Test void manualPublish_withoutTargetIds_queuesEveryEnabledTargetOfSource() { }
@Test void manualPublish_targetOfOtherSource_400AndNothingWritten() { }
@Test void manualPublish_jobAlreadyQueued_returnsExistingJob() { }
@Test void republish_afterSucceeded_queuesNewJob() { }
@Test void viewerRole_returns403() { }          // RUN_TRIGGER missing
@Test void versionOfOtherOrg_returns404() { }
@Test void flagOff_returns404() { }
@Test void jobGet_returnsStatusAndRegistryUrl() { }
@Test void jobLog_missingLogRef_returns404() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*PUB07*'`

- [ ] **Step 3: Implement**
  - `PublishController` (`@RestController`, `@RequiresFlag(FeatureFlag.DIRECT_PUBLISH)` on the class). Resolve the version with `SdkVersionRepository.findById(vid)` (missing → `NOT_FOUND`), then `projectAccess.require(version.getProjectId(), Permission.RUN_TRIGGER)`.
  - `POST` logic is in `PublishJobService.publishVersion(String versionId, List<String> targetIds)`. It validates the ids, reuses an active job, inserts the rest, and returns the job list. The message sends are `afterCommit`.
  - `GET /publish-jobs/{jid}` and `/log`: load the job, then the run, then `projectAccess.require(run.getProjectId(), Permission.RUN_VIEW)`. Log is `ResponseEntity` with `MediaType.TEXT_PLAIN` and the stream from `ArtifactStorage.get(logRef)`; `NoSuchArtifactException` maps to `NOT_FOUND`.
  - Add `@Operation` summaries; the OpenAPI export in Task 3 picks them up.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*PUB07*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): manual publish, publish job read and log"`

### Task 3: Publish status on versions and the contract

- [ ] **Step 1: Write the failing test**

```java
@Test void versionsIncludePublishStatusPerRegistry() {
  // Version 1.2.0 with an npm job SUCCEEDED (registry_url https://www.npmjs.com/package/acme-sdk/v/1.2.0)
  // and an older npm job FAILED. GET /projects/{id}/versions:
  // publishes == [{"registry":"NPM","status":"SUCCEEDED","jobId":"<newest>","registryUrl":"https://www.npmjs.com/package/acme-sdk/v/1.2.0"}]
}
@Test void versionWithoutJobs_publishesEmpty() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*PUB07*'`

- [ ] **Step 3: Implement**
  - `PublishJobRecordRepository.findByRunIdIn(Collection<String> runIds)`. `VersionService.list` loads all jobs for the listed runs in one query and groups them by run, then by registry, keeping the newest by `createdAt`.
  - Add `publishes` to `VersionResponse` (last component) and `PublishStatusResponse` as in **Produces**.
  - Contract: run `scripts/export-openapi.sh` from the repo root, then commit `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts`. Both are excluded from the size count.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*PUB07*' && cd ../frontend && pnpm vitest run src/features/versions`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): publish status per registry on versions"`

### Task 4: Job completion and PublishFinished

- [ ] **Step 1: Write the failing test**

```java
// domain/src/test/java/dev/emitkit/domain/PublishJobFinisherIT.java (extends PostgresIT)
@Test void finish_succeeded_setsStatusAndEmitsPublishFinishedOnce() { }
@Test void finish_failed_carriesFailureCode() { }
@Test void finish_skipped_emitsNoEvent() { }
@Test void redeliveredFinish_changesNothingAndEmitsNoSecondEvent() { }
@Test void finish_unknownJob_notFound() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*PublishJobFinisherIT*'`

- [ ] **Step 3: Implement** `PublishJobFinisher` as in **Produces**. Use the `DomainEventPublisher` bean from NTF-01 (no new outbox code here). Then wire it in: PUB-04's `PublishJobRunner` writes the terminal status itself today. Replace that write with `publishJobFinisher.finish(jobId, status, registryUrl, logRef, failureCode)`, mapping `PublishOutcome.Status` to `PublishJobStatus` (`FAILED` carries the failure code from the classified output). If PUB-04 is not on `main` when this PR is opened, ship the finisher and its tests only, and say in the PR that PUB-04's runner must call it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests '*PublishJobFinisherIT*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): publish job completion emits PublishFinished"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-07`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start (PUB-09 needs the `publishes` field, the job endpoints and the log endpoint).
