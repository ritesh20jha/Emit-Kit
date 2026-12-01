# NTF-03 · Notification channels, rules and mutes API

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the admin API for notification channels (email, Slack, Discord), the event-to-channel rules, the per-user project email mutes, and a "send test" endpoint that writes to the outbox.

**Lane:** API · **Depends on:** [NTF-01](NTF-01-outbox-relay.md), [AUD-01](AUD-01-audit-core.md), [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-03`

**Spec:** v2 §7 (tables, senders, mutes), §9 (endpoints)

**Flag:** `NOTIFICATIONS` (every endpoint in this ticket, 404 when off)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V16__notification_channels.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/NotificationChannel.java`, `NotificationChannelKind.java`, `NotificationChannelRepository.java`, `NotificationRule.java`, `NotificationRuleRepository.java`, `NotificationMute.java`, `NotificationMuteId.java`, `NotificationMuteRepository.java`
- Create **only if it is not on `main` yet**: `backend/domain/src/main/java/dev/emitkit/domain/NotificationEvent.java` (NTF-06 creates the same file; whichever lands second keeps the existing one; the content must be identical: the seven values in the order of v2 §7)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/jobs/EncryptedColumns.java` (register `notification_channels.target_enc` so the rewrap job covers it)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/notifications/NotificationChannelController.java`, `NotificationRuleController.java`, `NotificationMuteController.java`, `NotificationChannelService.java`, `NotificationTargets.java` (validation and masking), `ChannelRequest.java`, `ChannelPatchRequest.java`, `ChannelResponse.java`, `RuleDto.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectDetail.java` (add `emailMuted`), `ProjectController.java` (`toDetail` builds `ProjectDetail`, so it fills the field; `ProjectService` does not build it). PRV-01 and SRC-10 also touch these two files; rebase carefully
- Test: `backend/api-app/src/test/java/dev/emitkit/api/notifications/NTF03ChannelsIT.java`, `NTF03RulesMutesIT.java`
- Regenerate: `scripts/export-openapi.sh` output and `frontend/src/lib/api/generated/**` (the contract, in this same PR)

## Interfaces

- **Consumes:** `DomainEventPublisher` and `TestNotification(id, orgId, occurredAt, channelId, requestedByUserId)` (NTF-01); `@Audited(action, targetType, target, org, metadata)` (AUD-01; `org` is required); `@RequiresFlag(FeatureFlag.NOTIFICATIONS)` (FLAG-01); `SecretCipher` with `SecretContext` (common `secret`); `OrgAccessService.require(orgId, Permission)`; `Permission.MEMBER_ROLE_EDIT` (used as "admin", as TOK-01 does); `Permission.RUN_VIEW`; `AppException(ErrorCode, detail)`.
- **Produces:**

**Tables** (`V16__notification_channels.sql`):

```sql
CREATE TABLE notification_channels (
    id             varchar(26)  PRIMARY KEY,
    org_id         varchar(26)  NOT NULL REFERENCES organizations (id),
    kind           varchar(16)  NOT NULL CONSTRAINT notification_channels_kind_check
                       CHECK (kind IN ('EMAIL', 'SLACK', 'DISCORD')),
    name           varchar(255) NOT NULL,
    target_enc     text         NOT NULL,
    enabled        boolean      NOT NULL DEFAULT true,
    last_error     varchar(1000),
    last_error_at  timestamptz,
    created_by     varchar(26)  NOT NULL REFERENCES users (id),
    created_at     timestamptz  NOT NULL,
    updated_at     timestamptz  NOT NULL
);
CREATE INDEX notification_channels_org_idx ON notification_channels (org_id);

CREATE TABLE notification_rules (
    id          varchar(26)  PRIMARY KEY,
    org_id      varchar(26)  NOT NULL REFERENCES organizations (id),
    project_id  varchar(26)  REFERENCES projects (id),              -- NULL = all projects
    event       varchar(32)  NOT NULL CONSTRAINT notification_rules_event_check
                    CHECK (event IN ('RUN_FAILED', 'RUN_SUCCEEDED', 'PR_OPENED', 'RELEASE_TAGGED',
                                     'APPROVAL_REQUIRED', 'PUBLISH_FAILED', 'PUBLISH_SUCCEEDED')),
    channel_id  varchar(26)  NOT NULL REFERENCES notification_channels (id) ON DELETE CASCADE
);
CREATE UNIQUE INDEX notification_rules_unique_idx
    ON notification_rules (org_id, event, channel_id, COALESCE(project_id, ''));
CREATE INDEX notification_rules_org_idx ON notification_rules (org_id);

CREATE TABLE notification_mutes (
    user_id     varchar(26) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    project_id  varchar(26) NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, project_id)
);
```

`created_at` and `updated_at` on channels are additions to v2 §7, for the UI. Note them in the PR.

**Enums in `domain`:** `NotificationChannelKind {EMAIL, SLACK, DISCORD}`. `NotificationEvent {RUN_FAILED, RUN_SUCCEEDED, PR_OPENED, RELEASE_TAGGED, APPROVAL_REQUIRED, PUBLISH_FAILED, PUBLISH_SUCCEEDED}`. Both stored by name (`@Enumerated(STRING)`).

**Entities:** `NotificationChannel extends BaseEntity` with methods `rename(String)`, `setEnabled(boolean)`, `replaceTarget(String targetEnc)`, `recordError(String message, Instant now)`, `clearError()`. `NotificationRule extends BaseEntity` (`orgId`, `projectId` nullable, `event`, `channelId`). `NotificationMute` uses a composite key `NotificationMuteId(String userId, String projectId)`, in the same style as `OrgMember` / `OrgMemberId`.

**Target encryption.** `target_enc = secretCipher.encrypt(targetPlaintext, new SecretContext("notification_channels", "target_enc", channel.getId()))`. The id exists before the row is written (`BaseEntity`), so this works on create. Add `new EncryptedColumn("notification_channels", "target_enc", "id")` to `EncryptedColumns.ALL` so key rotation rewraps it.

**OpenAPI schema names.** The generated names are the record names: `ChannelRequest`, `ChannelPatchRequest`, `ChannelResponse`, `RuleDto` (NTF-07 consumes these exact names). Do not add `@Schema(name = …)` overrides. The rules endpoints take and return a bare JSON array of `RuleDto`, with no wrapper object.

**Target formats** (validated in `NotificationTargets`; stored plaintext is the normalised form):
- `EMAIL`: comma-separated list, trimmed. 1 to 10 addresses. Each matches `^[^\s@]+@[^\s@]+\.[^\s@]+$`. Stored as `a@x.com,b@y.org`.
- `SLACK`: `https` URL, host `hooks.slack.com`, path starting `/services/`.
- `DISCORD`: `https` URL, host `discord.com`, path starting `/api/webhooks/`.
- Anything else → `400 VALIDATION_FAILED`.

**Response masking.** `target` in every response: `EMAIL` shows the full list. `SLACK` and `DISCORD` show only `{host}/…`, for example `hooks.slack.com/…`. The full webhook URL is never returned and never logged.

**Endpoints** (all behind `NOTIFICATIONS`):

| Method & path | Permission | Success | Notes |
|---|---|---|---|
| `GET /api/v1/orgs/{orgId}/notification-channels` | `MEMBER_ROLE_EDIT` | 200 `[ChannelResponse]` | oldest first |
| `POST /api/v1/orgs/{orgId}/notification-channels` | `MEMBER_ROLE_EDIT` | 201 `ChannelResponse` | body `ChannelRequest` |
| `PATCH /api/v1/orgs/{orgId}/notification-channels/{cid}` | `MEMBER_ROLE_EDIT` | 200 `ChannelResponse` | body `ChannelPatchRequest`; absent fields unchanged |
| `DELETE /api/v1/orgs/{orgId}/notification-channels/{cid}` | `MEMBER_ROLE_EDIT` | 204 | rules cascade |
| `POST /api/v1/orgs/{orgId}/notification-channels/{cid}/test` | `MEMBER_ROLE_EDIT` | 202 `{"status":"queued"}` | writes `TestNotification` to the outbox; works even when the channel is disabled |
| `GET /api/v1/orgs/{orgId}/notification-rules` | `MEMBER_ROLE_EDIT` | 200 `[RuleDto]` | |
| `PUT /api/v1/orgs/{orgId}/notification-rules` | `MEMBER_ROLE_EDIT` | 200 `[RuleDto]` | body is a JSON array; replace all in one transaction |
| `PUT /api/v1/me/notification-mutes/{projectId}` | `RUN_VIEW` on project | 204 | idempotent |
| `DELETE /api/v1/me/notification-mutes/{projectId}` | `RUN_VIEW` on project | 204 | idempotent |

Request and response JSON:

```json
// ChannelRequest (POST)
{"kind":"SLACK","name":"Release room","target":"https://hooks.slack.com/services/T000/B000/xxxx","enabled":true}
// ChannelPatchRequest (PATCH): any subset of name, target, enabled. "kind" present -> 400.
// ChannelResponse
{"id":"01J…","kind":"SLACK","name":"Release room","enabled":true,"target":"hooks.slack.com/…",
 "lastError":null,"lastErrorAt":null,"createdAt":"2026-11-29T10:00:00Z"}
// RuleDto (array element)
{"event":"RUN_FAILED","projectId":null,"channelId":"01J…"}
```

Rules validation (PUT): `channelId` must be a channel of this org, `projectId` (when not null) must be a non-deleted project of this org, the same `(event, channelId, projectId)` may appear once, and the list may hold at most 500 items. Any failure → `400 VALIDATION_FAILED`, and nothing is saved.

`ProjectDetail` gains `"emailMuted": boolean` (true when the current user has a mute row for this project; `false` when the flag is off). The field is always present and REQUIRED in the schema. It is also `false` when the principal is not an `EmitKitUser` (an API token from TOK-02): check `authentication.getPrincipal() instanceof EmitKitUser u` rather than calling `OrgAccessService.currentUserId()`, which throws for other principals.

**Audit.** POST, PATCH and DELETE on a channel are audited with action `notification.channel_update`, `targetType = "notification_channel"` and `org = "#orgId"`:
- POST: `target = "#result.id"`, `metadata = "{op: 'create', kind: #request.kind().name()}"`.
- PATCH: `target = "#cid"`, `metadata = "{op: 'update', changedFields: #request.changedFields()}"`. `ChannelPatchRequest.changedFields()` returns the sorted names of the non-null fields (`enabled`, `name`, `target`).
- DELETE: `target = "#cid"`, `metadata = "{op: 'delete'}"`.

Metadata holds field names only, never a target value. If AUD-01's SpEL cannot reach `#result` for the POST, call `AuditRecorder.record(...)` from the service after the save instead, with the same values.

**Outbox.** `POST …/test` calls `DomainEventPublisher.publish(new TestNotification(Ids.newUlid(), orgId, Instant.now(), cid, OrgAccessService.currentUserId()))` inside one `@Transactional` service method. There is no `Clock` bean in api-app.

## Tasks

### Task 1: Migration, entities and target validation

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/notifications/NTF03ChannelsIT.java
@Test void slackTarget_httpScheme_400() { }
@Test void slackTarget_wrongHost_400() { }
@Test void discordTarget_wrongPath_400() { }
@Test void emailTarget_elevenAddresses_400() { }
@Test void emailTarget_normalisedAndFullyShown() { }
// " a@x.com , b@y.org " -> stored "a@x.com,b@y.org"; response target "a@x.com,b@y.org".
@Test void webhookTarget_storedEncrypted_responseMaskedToHost() { }
// response target == "hooks.slack.com/…"; target_enc != plaintext; decrypt(target_enc) == plaintext.
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :api-app:test --tests '*NTF03ChannelsIT'`

- [ ] **Step 3: Implement**

  - `V16__notification_channels.sql` as in **Produces**.
  - Entities, enums and repositories. `NotificationChannelRepository.findByOrgIdOrderByCreatedAtAsc(String)` and `findByIdAndOrgId(String, String)`. `NotificationRuleRepository.findByOrgId(String)` and `deleteByOrgId(String)`. `NotificationMuteRepository` with `findByUserIdAndProjectId` and `deleteByUserIdAndProjectId`.
  - `NotificationMuteRepository` also declares `boolean existsByUserIdAndProjectId(String, String)`.
  - `NotificationTargets` with `static String normalise(NotificationChannelKind kind, String raw)` (throws `AppException(VALIDATION_FAILED, …)`) and `static String mask(NotificationChannelKind kind, String plaintext)`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests '*NTF03ChannelsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): notification channel schema and target validation"`

### Task 2: Channel CRUD, send-test, audit

- [ ] **Step 1: Write the failing test**

```java
@Test void create_201_returnsMaskedChannel() { }
@Test void patch_absentFieldsUnchanged() { }
@Test void patch_withKind_400() { }
@Test void delete_cascadesRules() { }
@Test void test_202_writesOneTestNotificationToOutbox() { }
// one outbox row, type TestNotification, data.channelId == cid, data.requestedByUserId == caller.
@Test void test_channelOfOtherOrg_404() { }
@Test void nonAdmin_403() { }
@Test void flagOff_404() { }
@Test void channelUpdate_auditMetadataHasNoTargetValue() { }
// create, patch(target) and delete each write one audit_events row: action "notification.channel_update",
// target_type "notification_channel", org_id == orgId, target_id == cid; metadata.op is create/update/delete;
// patch metadata.changedFields == ["target"]; no row's metadata contains "hooks.slack.com" or "/services/".
@Test void schemaNames_matchRecordNames() { }
// the exported OpenAPI document has components ChannelRequest, ChannelPatchRequest, ChannelResponse, RuleDto,
// and the rules GET/PUT schemas are arrays of RuleDto.
@Test void targetNeverReturnedInFull_onAnyEndpoint() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests '*NTF03ChannelsIT'`

- [ ] **Step 3: Implement**

  - `NotificationChannelController` at `/api/v1/orgs/{orgId}/notification-channels`, with `@RequiresFlag(FeatureFlag.NOTIFICATIONS)` on the class. Each method calls `orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT)` first.
  - `NotificationChannelService` holds the logic. Create: normalise, build the entity, encrypt, save. Update: `replaceTarget` only when `target` is present. Delete: `repository.delete`. Test: load the channel with `findByIdAndOrgId`, which throws `AppException(NOT_FOUND)` when it is missing, then publish.
  - Audit create, patch and delete as in **Audit** (with `org = "#orgId"` and `targetType = "notification_channel"`).
  - Respond with `ChannelResponse`, which decrypts `target_enc` only to mask it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests '*NTF03ChannelsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): notification channel CRUD and send-test endpoint"`

### Task 3: Rules, mutes and ProjectDetail.emailMuted

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/notifications/NTF03RulesMutesIT.java
@Test void rulesPut_replacesAllInOneTransaction() { }
@Test void rulesPut_channelFromOtherOrg_400_andNothingSaved() { }
@Test void rulesPut_duplicateTuple_400() { }
@Test void rulesPut_moreThan500_400() { }
@Test void rulesGet_returnsSavedListWithNullProjectForAllProjects() { }
@Test void mutePut_then_projectDetailEmailMutedTrue() { }
@Test void muteDelete_idempotent_204() { }
@Test void mute_withoutRunViewOnProject_403() { }
@Test void mute_projectOfOrgCallerIsNotIn_404() { }
@Test void mute_flagOnlyForThisOrg_allowlisted_204() { }
@Test void mute_flagOff_404() { }
@Test void projectDetail_emailMutedIsPerUser() { }   // user A muted, user B reads the same project -> false
@Test void projectDetail_emailMutedFalse_whenFlagOff() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests '*NTF03RulesMutesIT'`

- [ ] **Step 3: Implement**

  - `NotificationRuleController` at `/api/v1/orgs/{orgId}/notification-rules`: GET and PUT. PUT validates as in **Produces**, deletes with `deleteByOrgId`, then saves the new list. All in one `@Transactional` method.
  - `NotificationMuteController` at `/api/v1/me/notification-mutes/{projectId}`: PUT and DELETE. Call `projectAccess.require(projectId, Permission.RUN_VIEW)` (missing, deleted or other-org project → 404; no permission → 403), and use `OrgAccessService.currentUserId()` for the user id. Both are idempotent. The controller carries `@RequiresFlag(FeatureFlag.NOTIFICATIONS)`. The route has no `{orgId}`, but `{projectId}` is a path variable FLAG-01's `FlagOrgResolver` knows, so the flag is checked for the project's org (an unknown project id gives 404 from the resolver). Test it with `mute_flagOnlyForThisOrg_allowlisted_204` and `mute_flagOff_404`.
  - `ProjectDetail`: add `@Schema(requiredMode = REQUIRED) boolean emailMuted` as the last component (`ProjectController.toDetail` is the only constructor call today). `toDetail` is `private static` and is also used by `createProject`; make it an instance method and inject `NotificationMuteRepository` and `FeatureFlags` into `ProjectController`'s constructor. It fills the field from `existsByUserIdAndProjectId` for the current `EmitKitUser`, and `false` when `FeatureFlags.isEnabled(NOTIFICATIONS, project.getOrgId())` is off or the principal is not an `EmitKitUser`.
  - `EncryptedColumns.ALL`: add the `notification_channels.target_enc` entry.
  - Regenerate the OpenAPI export and the TS client in this PR (`scripts/export-openapi.sh`), as the README requires for backend contract changes.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests '*NTF03RulesMutesIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): notification rules, project mutes and emailMuted"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), the v1 suite, and the regenerated OpenAPI and TS client.
- [ ] With `NOTIFICATIONS` off, every endpoint returns 404 and `ProjectDetail.emailMuted` is `false`.
- [ ] `target` never appears in full in any response or audit row.
- [ ] PR description lists what this ticket **Produces** (tables, the endpoint table, target formats, the `TestNotification` publish) so NTF-04 and NTF-07 can start.
