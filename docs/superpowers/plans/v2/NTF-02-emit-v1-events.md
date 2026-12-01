# NTF-02 · Emit domain events from the v1 flow

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Publish `RunFinished` (from every terminal status write, in the worker and in the API), `ApprovalRequested` and `PrOpened` from the worker, and `ReleaseTagged` from the API, each in the same transaction as the state change it reports.

**Lane:** WRK · **Depends on:** [NTF-01](NTF-01-outbox-relay.md), [RUN-06](RUN-06-run-model-v2.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-02`

**Spec:** v2 §7 (domain events)

**Flag:** none. Events are written whether or not notifications are on. The events are inert until a consumer that checks `NOTIFICATIONS` or `IN_APP_FEED` acts on them. The v1 pipeline behaves the same.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/java/dev/emitkit/domain/RunEvents.java` (builds and publishes the run events; in `domain` so both apps share it)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/events/EventsRabbitConfig.java` and `backend/worker-app/src/main/java/dev/emitkit/worker/config/WorkerPersistenceConfig.java` (add `RunEvents.class` to the `@Import` that NTF-01 added for `DomainEventPublisher`; neither app scans `dev.emitkit.domain`)
- Modify, every terminal status write (all already run inside a transaction on a locked row, and all already skip a run that is terminal):
  - Worker: `steps/FinalizeStep.java` (`finish()`, `SUCCESS`), `pipeline/PipelineRunner.java` (`markFailed`, `FAILED`), `messaging/GenerationJobListener.java` (`failInternal`, `FAILED`), `messaging/RetryRouter.java` (`giveUp`, `FAILED`), `messaging/CancelCleanup.java` (`cancelled`, `CANCELLED`)
  - API: `runs/JobPublisher.java` (`markFailed`, `FAILED`), `runs/RunService.java` (`cancel` of a non-running run and `decideApproval` with `REJECTED`, both `CANCELLED`), `projects/ProjectService.java` (`cancelInFlightRuns`, `CANCELLED`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/BreakingGateStep.java` (`ApprovalRequested` in `requestApproval`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/CommitOutputStep.java` (`PrOpened` when the run had no PR yet)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/MergeTagHandler.java` (`ReleaseTagged` when `createTag` returns `true`)
- Modify (tests whose constructors change): `WRK01PipelineRunnerTest`, `WRK05BreakingGateTest`, `WRK09CommitOutputTest`, `WRK10FinalizeTest`, `WRK11RetryCancelIT`, and any api-app test that builds `JobPublisher`, `RunService` or `ProjectService` by hand. Pass a `RunEvents` built over a recording `DomainEventPublisher`.
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/events/NTF02EventsIT.java`, `backend/api-app/src/test/java/dev/emitkit/api/events/NTF02ApiRunEventsIT.java`, `backend/api-app/src/test/java/dev/emitkit/api/webhooks/NTF02ReleaseTaggedIT.java`

## Interfaces

- **Consumes** (from NTF-01): `DomainEventPublisher.publish(DomainEvent)`; the records `RunFinished`, `ApprovalRequested`, `PrOpened`, `ReleaseTagged` and their fields exactly as in NTF-01 **Produces**.
- **Produces:** the rules below. Consumers (NTF-04, NTF-06, E2E-02) rely on them.
  - **When each event fires:**
    - `RunFinished` fires **once** per run, when the run moves to a terminal status (`SUCCESS`, `FAILED` or `CANCELLED`), at every site listed in **Files**, worker or API. It is written in the same transaction that saves the terminal status. A run that is already terminal does not fire it again: each site already skips terminal runs (`PipelineRunner.update`, `RunUpdates.ifRunning`, the status checks in `RunService` and `ProjectService`), so the publish goes inside that existing branch and no new guard is added.
    - **Two kinds of run never emit `RunFinished`, on purpose** (the rule lives in `RunEvents.runFinished`, so every terminal site above gets it without its own check):
      1. A run whose trigger is `PR_PREVIEW` (added by [RUN-06](RUN-06-run-model-v2.md)). A preview run ends on every push to a PR; emitting would notify for each one. `runFinished` returns without publishing when `run.getTrigger() == RunTrigger.PR_PREVIEW`. The check applies to a preview run's `SUCCESS`, `FAILED` and `CANCELLED` alike.
      2. A run that [SRC-07](SRC-07-spec-from-url-pipeline.md)'s pipeline ends through `StepResult.Done` ("no changes": the spec is unchanged, so nothing was generated). SRC-07 writes that terminal status without calling `RunEvents`, so a daily scheduled run on an unchanged spec does not notify anyone. **This ticket adds no emission for the `Done` path**; do not add one to `PipelineRunner` when SRC-07 lands.
    - `ApprovalRequested` fires once, in `BreakingGateStep.requestApproval`, inside the `if (approval.isEmpty())` branch that creates the `RunApproval`. Resuming a run after approval finds the approval and does not fire it again.
    - `PrOpened` fires only when the run had no PR yet: inside the `saveRun` consumer that sets `prUrl`/`prNumber`, publish only when `r.getPrNumber() == null` before the set. A redelivered job that gets the same PR back from `openPr` fires nothing.
    - `ReleaseTagged` fires once per tag that `VcsClient.createTag` returns `true` for, so a run with MCP output can fire two (`sdk/v1.2.0` and `mcp/v1.2.0`). A `false` return (tag already exists) fires nothing, which also makes a webhook redelivery after success silent. Known gap, accepted: if the process dies after `createTag` and before the event transaction commits, the redelivery finds the tag and the event is lost.
  - **Field values:**
    - `orgId` comes from `project.getOrgId()`. `projectId` and `repoFullName` come from the project.
    - `runId` is `GenerationRun.getId()`. `trigger` is the `RunTrigger` name.
    - `version` is `generation_runs.sdk_version`, or `null` if none was set.
    - `durationMs` is `Duration.between(startedAt, finishedAt).toMillis()`, or `null` when `startedAt` is `null`.
    - `failureCode` is `generation_runs.failure_code`, or `null`.
    - `specSourceId` is `null` for now.
    - `breakingChangeCount` is `BreakingGateStep.Output.breakingChanges()`.
    - `prUrl` and `prNumber` are the values the commit step just got from the VCS.
    - `tag` is the exact tag string passed to `createTag` (for example `sdk/v1.2.0`). `commitSha` is the merge commit SHA. `prNumber` is `pull_request.number` from the webhook payload.
  - **Ids and time:** `id = Ids.newUlid()` and `occurredAt = Instant.now()`, both made once when the event is built. There is no `Clock` bean in either app. A redelivered job cannot create a second event, because the step's transaction either commits with its event or rolls back with it, and the terminal check skips the second write.

## Tasks

### Task 1: RunEvents helper and RunFinished at finalize and terminal failure/cancel (worker)

- [ ] **Step 1: Write the failing test**

```java
// backend/worker-app/src/test/java/dev/emitkit/worker/events/NTF02EventsIT.java
@Test void finalizeSuccess_publishesRunFinishedSuccess_inSameTransaction() { }
// Asserts: one outbox row; type RunFinished; payload data.status == "SUCCESS";
// data.durationMs == finishedAt - startedAt in ms; data.version == sdk_version.
@Test void terminalFailure_publishesRunFinishedFailed_withFailureCode() { }
// data.status == "FAILED"; data.failureCode == run.failure_code.
@Test void cancel_publishesRunFinishedCancelled() { }                // CancelCleanup
@Test void retryGiveUp_publishesRunFinishedFailed() { }              // RetryRouter.giveUp
@Test void internalFailure_publishesRunFinishedFailed() { }          // GenerationJobListener.failInternal
@Test void alreadyTerminalRun_secondTerminalWrite_publishesNothing() { }
@Test void durationMs_isNull_whenRunNeverStarted() { }
@Test void previewRun_emitsNoRunFinished() { }
// A run with trigger PR_PREVIEW taken to SUCCESS (FinalizeStep path), then another to FAILED (markFailed path): zero outbox rows each time;
// a MANUAL run through the same code paths still writes one.
@Test void publishFails_rollsBackRunStatusAndEvent() { }
// Force DomainEventPublisher to throw. Run row stays RUNNING; zero outbox rows.
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :worker-app:test --tests '*NTF02EventsIT'`

- [ ] **Step 3: Implement**

  - `RunEvents` (`@Component`, package `dev.emitkit.domain`, registered through the `@Import`s in **Files**): constructor takes `DomainEventPublisher`, `ProjectRepository`. Methods:
    - `void runFinished(GenerationRun run)` returns at once for a `PR_PREVIEW` run (see **When each event fires**); otherwise it builds `RunFinished` from the run's current (terminal) status, failure code, `sdkVersion`, `startedAt`/`finishedAt` and its project, and publishes it. Call it after the status and `finishedAt` are set.
    - `void approvalRequested(GenerationRun run, int breakingChanges)`
    - `void prOpened(GenerationRun run, int prNumber, String prUrl)`
    - `void releaseTagged(Project project, String tag, String commitSha, int prNumber)`
  - At each terminal site in **Files**, add one `runEvents.runFinished(run)` call inside the existing transactional consumer, right after the status write. Do not add transactions or guards; they already exist. Each class takes `RunEvents` as a new constructor argument (keep the existing test constructors, adding the argument).
  - Do not change any other worker or API behaviour.
  - API sites are covered by `NTF02ApiRunEventsIT`: `jobPublishFailure_publishesRunFinishedFailed`, `cancelQueuedRun_publishesRunFinishedCancelled`, `rejectApproval_publishesRunFinishedCancelled`, `deleteProject_cancelsInFlight_publishesOnePerRun`. Write them in this task too and run them with `./gradlew :api-app:test --tests '*NTF02ApiRunEventsIT'`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*NTF02EventsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): emit RunFinished in the terminal status transaction"`

### Task 2: ApprovalRequested and PrOpened (worker)

- [ ] **Step 1: Write the failing test**

```java
// in NTF02EventsIT
@Test void breakingGatePause_publishesApprovalRequestedOnce() { }
// Pause run -> one ApprovalRequested with breakingChangeCount == the gate's count.
// Approve and resume -> still exactly one ApprovalRequested in the outbox.
@Test void commitOutput_createdPr_publishesPrOpened() { }
// data.prNumber and data.prUrl equal what VcsClient returned.
@Test void commitOutput_redeliveredJobWithPrAlreadySaved_publishesNothing() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests '*NTF02EventsIT'`

- [ ] **Step 3: Implement**

  - `BreakingGateStep.requestApproval`: inside `if (approval.isEmpty())`, after the `RunApproval` is saved, call `runEvents.approvalRequested(run, count)`.
  - `CommitOutputStep`: in the `saveRun` consumer that sets `prUrl` and `prNumber`, read `r.getPrNumber()` first and call `runEvents.prOpened(r, prNumber, prUrl)` only when it was `null`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*NTF02EventsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): emit ApprovalRequested and PrOpened"`

### Task 3: ReleaseTagged in MergeTagHandler (api)

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/webhooks/NTF02ReleaseTaggedIT.java
@Test void createTagReturnsTrue_publishesReleaseTagged() { }
@Test void mcpOutput_twoTagsCreated_publishesTwoEvents() { }
// data.tag == "sdk/v1.2.0"; data.commitSha == merge_commit_sha; data.prNumber == PR number.
@Test void createTagReturnsFalse_publishesNothing() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :api-app:test --tests '*NTF02ReleaseTaggedIT'`

- [ ] **Step 3: Implement**

  `MergeTagHandler` is a package-private `@Component` with no transaction. Add `RunEvents` and a `TransactionTemplate` (built from the `PlatformTransactionManager`) to its constructor. Read `int prNumber = pull.path("number").asInt()`. In the tag loop, where `vcs.createTag(repo, tag, sha)` returns `true`, call `runEvents.releaseTagged(project, tag, sha, prNumber)` inside `transactions.executeWithoutResult(...)` with nothing else in it. The VCS call stays outside the transaction. `RunEvents` is imported through `EventsRabbitConfig` (api-app), so the handler is wired by Spring as before. Update the `MergeTagHandler` construction in `HOOK02PushMergeIT`'s test configuration only if it builds the handler by hand (check first; it normally autowires).

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests '*NTF02ReleaseTaggedIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): emit ReleaseTagged when a merge creates a tag"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] With the pipeline run end to end, each v1 run writes exactly one `RunFinished` and no duplicate events on redelivery. A `PR_PREVIEW` run writes none, and SRC-07's "no changes" `Done` path writes none (both on purpose).
- [ ] PR description lists what this ticket **Produces** (the firing rules and field values above) so NTF-04, NTF-06 and E2E-02 can start.
