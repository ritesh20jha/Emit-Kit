# AUD-02 · Audit the v1 actions

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Record an audit row for each v1 action in v2 §4.3 (project, config, spec, run and member changes), with actor, target and metadata, and nothing written when the action fails.

**Lane:** API · **Depends on:** [AUD-01](AUD-01-audit-core.md) · **Size budget:** ~450 changed lines (hard limit 1000) · **Branch:** `ticket/aud-02`

**Spec:** v2 §4.3 Actions · **Flag:** none. Rows are invisible until AUD-03 reads them. Every write is recorded whether or not `AUDIT_LOG` is on.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectService.java` (`link`, `softDelete`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ConfigService.java` (`append`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecService.java` (`save`; add a `TransactionTemplate` field built from the `PlatformTransactionManager` as `ProjectService` does)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunService.java` (`create`, `cancel`, `rerun`, `decideApproval`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/orgs/MembersController.java` (`updateMemberRole`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/audit/AUD02V1ActionsIT.java` (one class, one test group per action family; extends the same IT base as `RUN02RunActionsIT`)

## Interfaces

- **Consumes** (from [AUD-01](AUD-01-audit-core.md)): `@Audited` (`dev.emitkit.api.audit`) with attributes `action`, `targetType`, `target`, `org`, `metadata`; `AuditRecorder.record(orgId, action, targetType, targetId, metadata)`; `AuditScopes` bean `auditScopes` (`orgOfProject`, `orgOfRun`); `AuditMetadata.changedFields` and `AuditMetadata.changed`; `AuditActorContext`.
- **Produces:** the action rows below. Each action name, target and metadata key is fixed.

| Action | Where | Mechanism | `targetType` / `target` | `org` | `metadata` |
|---|---|---|---|---|---|
| `project.create` | `ProjectService.link()`, after `attachWebhook` returns | programmatic, in `transactions.executeWithoutResult` | `project` / the new project id | the org id | `{}` |
| `project.delete` | `ProjectService.softDelete()`, inside its existing `transactions.executeWithoutResult` block | programmatic | `project` / `project.getId()` | `project.getOrgId()` | `{}` |
| `config.update` | `ConfigService.append()`, inside its existing transaction | programmatic | `project` / `projectId` | the org of the project | `AuditMetadata.changed(changedFields(previousFields, newFields))` |
| `spec.update` | `SpecService.save()`, after `vcs.putFile` succeeds | programmatic, in a new `TransactionTemplate` block | `project` / `projectId` | the org of the project | `{"commitSha": <commit sha>}` |
| `run.trigger` | `RunService.create()` | `@Audited` | `run` / `#result.id` | `@auditScopes.orgOfProject(#projectId)` | `{'trigger': #trigger.name(), 'dryRun': #dryRun}` |
| `run.cancel` | `RunService.cancel()` | `@Audited` | `run` / `#runId` | `@auditScopes.orgOfRun(#runId)` | `{}` |
| `run.rerun` | `RunService.rerun()` | `@Audited` | `run` / `#result.id` (the new run) | `@auditScopes.orgOfRun(#sourceRunId)` | `{'sourceRunId': #sourceRunId}` |
| `run.approve` / `run.reject` | `RunService.decideApproval()` | programmatic. The action is chosen from `decision`, which an annotation cannot do. | `run` / `runId` | `auditScopes.orgOfRun(runId)` | `{}` |
| `member.role_change` | `MembersController.updateMemberRole()` | `@Audited` (the method is already `@Transactional`) | `member` / `#userId` | `#orgId` | `{'role': #request.role.name()}` |

- **Rules that every row follows:**
  - Metadata never holds a secret, a spec body, a config value, or a comment. `config.update` records field names only.
  - Writes happen only after the operation succeeds. A thrown `AppException` leaves no row.
  - `RunService.rerun` calls `create` on itself, which skips the proxy, so `run.trigger` is not written for a rerun. Only `run.rerun` is written.

## Tasks

### Task 1: Project and config actions

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/audit/AUD02V1ActionsIT.java
@Test void projectCreate_recordsActorTargetOrg() { }      // createExisting -> one project.create row
@Test void projectCreate_webhookFailure_writesNothing() { }  // webhook registration throws, project rolled back, no row
@Test void projectDelete_recordsProjectTarget() { }
@Test void configUpdate_recordsChangedFieldNamesOnly() { }  // metadata.changedFields == ["languages"], no values
@Test void configUpdate_validationError_writesNothing() { }
@Test void specUpdate_recordsOneRowPerCommit() { }         // commitSha in metadata
@Test void specUpdate_conflict_writesNothing() { }         // SPEC_CONFLICT -> no row
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*AUD02V1ActionsIT'`

- [ ] **Step 3: Implement**
  - `link()`: after `attachWebhook` returns the project, call `auditRecorder.record(orgId, "project.create", "project", project.getId(), Map.of())` inside `transactions.executeWithoutResult`. Do not change where the webhook and rollback happen.
  - `softDelete()`: record `project.delete` inside the existing `transactions.executeWithoutResult` block.
  - `append()`: build the previous and new field maps from the `ProjectConfig` before and after the insert. Record `config.update` with `AuditMetadata.changed(AuditMetadata.changedFields(prev, next))`.
  - `SpecService.save()`: it has no transaction today. Add `TransactionTemplate`, and record `spec.update` in a `transactions.executeWithoutResult` after `putFile` returns the commit. Do not record it on `SpecService.save` `generate` failures; those are already caught in `startRun`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit project and config and spec actions"`

### Task 2: Run actions

- [ ] **Step 1: Write the failing test**

```java
@Test void runTrigger_fromUser_actorUser() { }
@Test void runTrigger_fromWebhook_actorWebhook() { }      // push to the default branch touching the spec
@Test void runCancel_recordsRunTarget() { }
@Test void runCancel_whenNotCancellable_writesNothing() { }   // CONFLICT
@Test void rerun_recordsSourceRunMetadata() { }           // one run.rerun row; no run.trigger row
@Test void approve_recordsRunApprove() { }
@Test void reject_recordsRunRejectNotApprove() { }
@Test void approvalNotAwaiting_writesNothing() { }        // CONFLICT
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - Put `@Audited` on `create`, `cancel` and `rerun` with the rows in the table. Each method is already `@Transactional`.
  - In `decideApproval`, after the decision is applied, record `run.approve` when `decision == Decision.APPROVED`, otherwise `run.reject`. Use `auditRecorder.record(auditScopes.orgOfRun(runId), action, "run", runId, Map.of())`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit run trigger, cancel, rerun and approvals"`

### Task 3: Member role change

- [ ] **Step 1: Write the failing test**

```java
@Test void roleChange_recordsNewRoleInMetadata() { }      // metadata {"role": "EDITOR"}
@Test void roleChange_asEditor_forbiddenAndWritesNothing() { }
@Test void demoteLastAdmin_rejectedAndWritesNothing() { } // VALIDATION_FAILED
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - On `updateMemberRole`, add `@Audited(action = "member.role_change", targetType = "member", target = "#userId", org = "#orgId", metadata = "{'role': #request.role.name()}")`. The method is already `@Transactional`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit member role changes"`

---

## Done when

- [ ] All tasks above are committed on `ticket/aud-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] No flag. Every listed action writes one row when it succeeds and none when it fails.
- [ ] PR description lists the action names and metadata keys in the table above, so E2E-02 can assert them.
