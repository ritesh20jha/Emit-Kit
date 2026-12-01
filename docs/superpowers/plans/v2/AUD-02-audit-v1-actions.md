# AUD-02 · Audit the v1 actions

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Record an audit row for each v1 action in v2 §4.3 (project, config, spec, run and member changes), with actor, target and metadata, and nothing written when the action fails.

**Lane:** API · **Depends on:** [AUD-01](AUD-01-audit-core.md) · **Size budget:** ~600 changed lines (hard limit 1000) · **Branch:** `ticket/aud-02`

**Spec:** v2 §4.3 Actions · **Flag:** none. Rows are invisible until AUD-03 reads them. Every write is recorded whether or not `AUDIT_LOG` is on.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectService.java` (`link`, `softDelete`; the public constructor gains an `AuditRecorder` parameter)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ConfigService.java` (`save`, `append`; constructor gains `AuditRecorder`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecService.java` (`save`; constructor gains `AuditRecorder` and `PlatformTransactionManager`, from which it builds a `TransactionTemplate` as `ProjectService` does)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunService.java` (`create`, `cancel`, `rerun`, `decideApproval`; the package-private constructor gains `AuditRecorder` and `AuditScopes`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/orgs/MembersController.java` (`updateMemberRole`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/audit/AUD02V1ActionsIT.java` (one class, one test group per action family). It repeats the annotations of `RUN02RunActionsIT` (`@SpringBootTest` with `emitkit.vault.cipher=local` and the GitHub test credentials, `@AutoConfigureMockMvc`, `@Import({RedisTestConfig, PostgresTestConfig, RabbitTestConfig})`, the nested `SecurityMockMvcSupport`) and mocks `VcsProvider` with `@MockitoBean` as `PRJ01CreateProjectIT` and `RUN05SaveAndGenerateIT` do. No test constructs these services directly, so the constructor changes break nothing.

Test data rule (AUD-01): audit rows cannot be deleted, so no `@BeforeEach` cleanup of `audit_events`. Every test uses fresh ids (new org, project and run per test) and selects rows by `target_id` / `org_id`, never `count(*)` on the table.

## Interfaces

- **Consumes** (from [AUD-01](AUD-01-audit-core.md)): `@Audited` (`dev.emitkit.api.audit`) with attributes `action`, `targetType`, `target`, `org`, `metadata`; `AuditRecorder.record(orgId, action, targetType, targetId, metadata)`; `AuditScopes` bean `auditScopes` (`orgOfProject`, `orgOfRun`); `AuditMetadata.changedFields` and `AuditMetadata.changed`; `AuditActorContext`.
- **Produces:** the action rows below. Each action name, target and metadata key is fixed.

| Action | Where | Mechanism | `targetType` / `target` | `org` | `metadata` |
|---|---|---|---|---|---|
| `project.create` | `ProjectService.link()`, in the **same transaction as `attachWebhook`** (the last write that makes the project whole) | programmatic | `project` / the new project id | the org id | `{}` |
| `project.delete` | `ProjectService.softDelete()`, inside its existing `transactions.executeWithoutResult` block, in the same lambda that calls `markDeleted` | programmatic | `project` / `p.getId()` | `p.getOrgId()` | `{}` |
| `config.update` | `ConfigService.append()`, inside the transaction opened by `save` | programmatic | `project` / `projectId` | `project.getOrgId()` (from `projectAccess.require`) | `AuditMetadata.changed(names)`, see **Config field names** below |
| `spec.update` | `SpecService.save()`, in its own short transaction right after `vcs.putFile` returns | programmatic | `project` / `projectId` | `project.getOrgId()` | `{"commitSha": <commit.sha()>}` |
| `run.trigger` | `RunService.create()` | `@Audited` | `run` / `#result.id` | `@auditScopes.orgOfProject(#projectId)` | `{'trigger': #trigger.name(), 'dryRun': #dryRun}` |
| `run.cancel` | `RunService.cancel()` | `@Audited` | `run` / `#runId` | `@auditScopes.orgOfRun(#runId)` | `{}` |
| `run.rerun` | `RunService.rerun()` | `@Audited` | `run` / `#result.id` (the new run) | `@auditScopes.orgOfRun(#sourceRunId)` | `{'sourceRunId': #sourceRunId}` |
| `run.approve` / `run.reject` | `RunService.decideApproval()`, after the decision is applied | programmatic, inside the method's own `@Transactional`. The action is chosen from `decision`, which an annotation cannot do. | `run` / `runId` | `auditScopes.orgOfProject(run.getProjectId())` | `{}` (the comment is never recorded) |
| `member.role_change` | `MembersController.updateMemberRole()` | `@Audited` (the method is already `@Transactional`) | `member` / `#userId` | `#orgId` | `{'role': #request.role().name()}` |

- **Rules that every row follows:**
  - Metadata never holds a secret, a spec body, a config value, or a comment. `config.update` records field names only.
  - Writes happen only after the operation succeeds, **in the same transaction as the business change**, so a rollback removes the row and a failed audit write rolls the change back. A thrown `AppException` leaves no row. The one exception is `spec.update`: the commit is already on the VCS host and cannot be undone, so an audit failure there is logged at ERROR and the save still returns its normal response (the same stance `SpecService.startRun` takes for a run that cannot start).
  - The actor comes from AUD-01's resolution: the session user for UI calls, `WEBHOOK` for runs started inside `GitHubWebhookController.dispatch`, `SYSTEM` for jobs. Later tickets (SCH-02, PRV-01) call `RunService.create` from jobs and webhooks, so their `run.trigger` rows get `SYSTEM` / `WEBHOOK` with no change here.
  - `SpecService.save` with `generate=true` writes `spec.update` and then, through `RunService.create`, `run.trigger`.
  - `RunService.rerun` calls `create` on itself, which skips the proxy, so `run.trigger` is not written for a rerun. Only `run.rerun` is written.

- **Config field names.** `config.update` lists the `ConfigRequest` field names that changed: `versionStrategy`, `outputs`, `sdkLanguages`, `outputDir`, `npmScope`, `pypiName`, `mavenGroupId`, `mavenArtifactId`, `breakingGate`, `lintFailOn`, `aiProvider`, `aiModel`, `aiApiKey`. In `append`, build `Map<String,Object>` before/after (a `LinkedHashMap`, nulls allowed) from the previous and new `ProjectConfig` getters for every name except `aiApiKey`, and take `AuditMetadata.changedFields(before, after)`. Never compare `aiApiKeyEnc` values: each row's ciphertext is bound to its own id, so the stored value differs on every save. Add `"aiApiKey"` to the list when `request.aiApiKey() != null` and the submission is not an empty string over a row that had no key (a replacement or a clear counts, "keep" does not), then sort. The key value is never put in any map.

## Tasks

### Task 1: Project and config actions

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/audit/AUD02V1ActionsIT.java
@Test void projectCreate_recordsActorTargetOrg() { }      // createExisting as user U: one row, action project.create, actor USER/U, target_type project, target_id = new project id, org_id = the org
@Test void projectCreate_createNewRepo_alsoOneRow() { }    // the createNew path goes through link() too: exactly one row
@Test void projectCreate_webhookFailure_writesNothing() { }  // webhook registration throws: project removed, no row for that org
@Test void projectCreate_auditWriteFails_projectAndWebhookRemoved() { }  // @MockitoSpyBean AuditRecorder throws: 5xx, no project row, vcs.deleteWebhook called
@Test void projectDelete_recordsProjectTarget() { }       // DELETE project: one project.delete row, org_id of the project, same id as the project
@Test void projectDelete_calledTwice_secondWritesNothing() { }  // second DELETE is 404 and adds no row
@Test void configUpdate_recordsChangedFieldNamesOnly() { }  // change sdkLanguages only: metadata == {"changedFields":["sdkLanguages"]}
@Test void configUpdate_keyKept_aiApiKeyNotListed() { }    // aiApiKey omitted: changedFields has no "aiApiKey" although the ciphertext differs
@Test void configUpdate_keyReplaced_listsFieldNameNeverValue() { }  // aiApiKey "sk-new-secret": changedFields contains "aiApiKey"; the serialized metadata does not contain "sk-new-secret"
@Test void configUpdate_validationError_writesNothing() { }
@Test void configUpdate_versionClash_writesNothing() { }   // CONFLICT from the unique (project, version) key: no row
@Test void specUpdate_recordsOneRowPerCommit() { }         // commitSha in metadata equals the commit returned to the client
@Test void specUpdate_conflict_writesNothing() { }         // SPEC_CONFLICT -> no row
@Test void specUpdate_auditWriteFails_saveStillSucceeds() { }  // spied recorder throws: 200, commit stands, no row
@Test void specUpdateWithGenerate_writesSpecUpdateAndRunTrigger() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*AUD02V1ActionsIT'`

- [ ] **Step 3: Implement**
  - `link()`: it saves the project in one transaction, registers the webhook, then runs `attachWebhook` in another. Replace the call inside the second `try` with `transactions.execute(status -> { Project p = attachWebhook(projectId, hook.id(), secretEnc); auditRecorder.record(orgId, "project.create", "project", projectId, Map.of()); return p; })`. `attachWebhook` has its own `transactions.execute`, which joins the outer one. A failing audit write then lands in the existing `catch` that removes the webhook and the project row. Do not touch `reRegisterWebhook`, which also calls `attachWebhook` and is not audited.
  - `softDelete()`: inside `projects.findById(project.getId()).ifPresent(p -> { p.markDeleted(now); record(p.getOrgId(), "project.delete", "project", p.getId(), Map.of()); })`, so a row that is already gone writes nothing.
  - `ConfigService.save`: keep the `Project` that `projectAccess.require(projectId, CONFIG_EDIT)` returns and pass `project.getOrgId()` to `append`. `append` builds the before/after maps and records `config.update` as in **Config field names**, after `configs.saveAndFlush(config)`.
  - `SpecService.save()`: it has no transaction today (no database transaction is held during the VCS call). Build `new TransactionTemplate(transactionManager)`; after `putFile` returns `commit`, run `try { transactions.executeWithoutResult(s -> auditRecorder.record(project.getOrgId(), "spec.update", "project", projectId, Map.of("commitSha", commit.sha()))); } catch (RuntimeException e) { LOG.error("could not audit spec update of project {} at {}", projectId, commit.sha(), e); }`. It runs before `startRun`, so the `run.trigger` row, written by `RunService.create`, comes second.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit project and config and spec actions"`

### Task 2: Run actions

- [ ] **Step 1: Write the failing test**

```java
@Test void runTrigger_fromUser_actorUser() { }            // POST /projects/{id}/runs: row run.trigger, actor USER, target = the new run id, metadata {"trigger":"MANUAL","dryRun":false}
@Test void runTrigger_fromWebhook_actorWebhook() { }      // signed push to the default branch touching the spec, as HOOK02PushMergeIT.pushToDefaultBranchTouchingSpec_createsOneWebhookRun: actor WEBHOOK, actor_id NULL, metadata trigger WEBHOOK
@Test void runTrigger_unknownProject_writesNothing() { }
@Test void runCancel_recordsRunTarget() { }               // target_id = the run id, org_id = the project's org
@Test void runCancel_whenNotCancellable_writesNothing() { }   // CONFLICT
@Test void rerun_recordsSourceRunMetadata() { }           // one run.rerun row (target = the new run, metadata {"sourceRunId": ...}); no run.trigger row for the new run
@Test void approve_recordsRunApprove() { }
@Test void reject_recordsRunRejectNotApprove() { }        // body comment "secret-comment" appears in no row
@Test void approvalNotAwaiting_writesNothing() { }        // CONFLICT
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - Put `@Audited` on `create`, `cancel` and `rerun` with the attributes in the table. Each method is already `@Transactional`, so the audit row is written in its transaction. `rerun` calls `create` on `this`, which bypasses the proxy: that is why no `run.trigger` row is written for a rerun.
  - In `decideApproval`, at the end of the method (after the status change in both branches), record `run.approve` when `decision == Decision.APPROVED`, otherwise `run.reject`: `auditRecorder.record(auditScopes.orgOfProject(run.getProjectId()), action, "run", runId, Map.of())`. The comment is not recorded.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit run trigger, cancel, rerun and approvals"`

### Task 3: Member role change

- [ ] **Step 1: Write the failing test**

```java
@Test void roleChange_recordsNewRoleInMetadata() { }      // PATCH member M to EDITOR: row member.role_change, target_type member, target_id M, org_id the org, metadata {"role": "EDITOR"}
@Test void roleChange_asEditor_forbiddenAndWritesNothing() { }
@Test void demoteLastAdmin_rejectedAndWritesNothing() { } // VALIDATION_FAILED, no row
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - On `updateMemberRole`, add `@Audited(action = "member.role_change", targetType = "member", target = "#userId", org = "#orgId", metadata = "{'role': #request.role().name()}")`. The method is already `@Transactional`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit member role changes"`

---

## Done when

- [ ] All tasks above are committed on `ticket/aud-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] No flag. Every listed action writes one row when it succeeds and none when it fails.
- [ ] PR description lists the action names and metadata keys in the table above, so E2E-02 can assert them.
