# NTF-02 · Emit domain events from the v1 flow

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Publish `RunFinished`, `ApprovalRequested` and `PrOpened` from the worker, and `ReleaseTagged` from the API, each in the same transaction as the state change it reports.

**Lane:** WRK · **Depends on:** [NTF-01](NTF-01-outbox-relay.md) · **Size budget:** ~450 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-02`

**Spec:** v2 §7 (domain events)

**Flag:** none. Events are written whether or not notifications are on. The events are inert until a consumer that checks `NOTIFICATIONS` or `IN_APP_FEED` acts on them. The v1 pipeline behaves the same.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/events/RunEvents.java` (builds the three worker events from a run, its project and the clock)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FinalizeStep.java` (`RunFinished` on success)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/PipelineRunner.java` (`RunFinished` on terminal `FAILED` and `CANCELLED`, wherever the runner writes those statuses)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/BreakingGateStep.java` (`ApprovalRequested` when the run pauses in `AWAITING_APPROVAL`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/CommitOutputStep.java` (`PrOpened` when a PR is created)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/MergeTagHandler.java` (`ReleaseTagged` when `createTag` returns `true`)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/events/NTF02EventsIT.java`, `backend/api-app/src/test/java/dev/emitkit/api/webhooks/NTF02ReleaseTaggedIT.java`

## Interfaces

- **Consumes** (from NTF-01): `DomainEventPublisher.publish(DomainEvent)`; the records `RunFinished`, `ApprovalRequested`, `PrOpened`, `ReleaseTagged` and their fields exactly as in NTF-01 **Produces**.
- **Produces:** the rules below. Consumers (NTF-04, NTF-06, E2E-02) rely on them.
  - **When each event fires:**
    - `RunFinished` fires **once** per run, when the run moves to a terminal status (`SUCCESS`, `FAILED` or `CANCELLED`). It is written in the same transaction that saves the terminal status. A run that is already terminal does not fire it again.
    - `ApprovalRequested` fires once, on the transition into `AWAITING_APPROVAL`. Resuming a run after approval does not fire it again.
    - `PrOpened` fires only when the commit step **creates** a PR. Updating an existing PR does not fire it.
    - `ReleaseTagged` fires only when `VcsClient.createTag` returns `true`. A `false` return (tag already exists) fires nothing.
  - **Field values:**
    - `orgId` comes from `project.getOrgId()`. `projectId` and `repoFullName` come from the project.
    - `runId` is `GenerationRun.getId()`. `trigger` is the `RunTrigger` name.
    - `version` is `generation_runs.sdk_version`, or `null` if none was set.
    - `durationMs` is `Duration.between(startedAt, finishedAt).toMillis()`, or `null` when `startedAt` is `null`.
    - `failureCode` is `generation_runs.failure_code`, or `null`.
    - `specSourceId` is `null` for now.
    - `breakingChangeCount` is `BreakingGateStep.Output.breakingChanges()`.
    - `prUrl` and `prNumber` are the values the commit step just got from the VCS.
    - `tag` is the exact tag string passed to `createTag` (for example `sdk/v1.2.0`). `commitSha` is the merge commit SHA.
  - **Ids and time:** `id = Ids.newUlid()` and `occurredAt = clock.instant()`, both made once when the event is built. A redelivered job cannot create a second event, because the step's transaction either commits with its event or rolls back with it.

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
@Test void cancel_publishesRunFinishedCancelled() { }
@Test void alreadyTerminalRun_secondTerminalWrite_publishesNothing() { }
@Test void publishFails_rollsBackRunStatusAndEvent() { }
// Force DomainEventPublisher to throw. Run row stays RUNNING; zero outbox rows.
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :worker-app:test --tests 'NTF02EventsIT'`

- [ ] **Step 3: Implement**

  - `RunEvents` (`@Component`, package `dev.emitkit.worker.events`): constructor takes `DomainEventPublisher`, `ProjectRepository`, `Clock`. Methods:
    - `RunFinished runFinished(GenerationRun run, String status)` builds the event and reads the project. It does not publish.
    - `ApprovalRequested approvalRequested(GenerationRun run, int breakingChanges)`
    - `PrOpened prOpened(GenerationRun run, int prNumber, String prUrl)`
    - `void publish(DomainEvent e)` delegates to the publisher.
  - In `FinalizeStep`, `PipelineRunner` (where it writes `FAILED` or `CANCELLED`), and the others: wrap the **existing** save of the status in `TransactionTemplate.executeWithoutResult(...)`, and call `runEvents.publish(runEvents.runFinished(run, "SUCCESS"))` inside that same block. Use a guard `if (run.getStatus().isTerminal()) return;` before the write so a second terminal write publishes nothing.
  - Do not change any other worker behaviour.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests 'NTF02EventsIT'`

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
@Test void commitOutput_updatedExistingPr_publishesNothing() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests 'NTF02EventsIT'`

- [ ] **Step 3: Implement**

  - `BreakingGateStep`: where it returns the pause (`AWAITING_APPROVAL`), publish `approvalRequested` inside the transaction that saves the pause. Check whether the run was already `AWAITING_APPROVAL` first. If it was, publish nothing.
  - `CommitOutputStep`: where the PR is created (not where an existing one is updated), publish `prOpened` in the same transaction that stores `pr_url` and `pr_number`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests 'NTF02EventsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): emit ApprovalRequested and PrOpened"`

### Task 3: ReleaseTagged in MergeTagHandler (api)

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/webhooks/NTF02ReleaseTaggedIT.java
@Test void createTagReturnsTrue_publishesReleaseTagged() { }
// data.tag == "sdk/v1.2.0"; data.commitSha == merge_commit_sha; data.prNumber == PR number.
@Test void createTagReturnsFalse_publishesNothing() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :api-app:test --tests 'NTF02ReleaseTaggedIT'`

- [ ] **Step 3: Implement**

  In `MergeTagHandler`, where `if (vcs.createTag(repo, tag, sha))` is true (around line 85), publish `ReleaseTagged` through `DomainEventPublisher`. Build it with `Ids.newUlid()`, the project's `orgId`, and `Clock`. Put the publish in a `TransactionTemplate` block with nothing else in it. `MergeTagHandler` has no state change of its own. The `@Transactional` boundary must cover the publish, so either use the same `TransactionTemplate` or add `@Transactional` to the method that calls it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'NTF02ReleaseTaggedIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): emit ReleaseTagged when a merge creates a tag"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] With the pipeline run end to end, each v1 run writes exactly one `RunFinished` and no duplicate events on redelivery.
- [ ] PR description lists what this ticket **Produces** (the firing rules and field values above) so NTF-04, NTF-06 and E2E-02 can start.
