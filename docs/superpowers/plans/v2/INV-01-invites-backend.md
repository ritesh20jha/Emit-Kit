# INV-01 · Invites + member removal backend

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let an admin invite a person by email with a role, let the invitee accept with a 7-day link, keep invited members through GitHub sync, and let an admin remove a member.

**Lane:** API · **Depends on:** [FLAG-01](FLAG-01-feature-flags.md), [AUD-01](AUD-01-audit-core.md), [NTF-01](NTF-01-outbox-relay.md) · **Size budget:** ~800 changed lines (hard limit 1000) · **Branch:** `ticket/inv-01`

**Spec:** v2 §4.2, §9 · **Flag:** `INVITES`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V15__org_invites.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/OrgInvite.java`, `OrgInviteRepository.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/invites/InviteService.java`, `InviteToken.java`, `InvitesController.java`, `CreateInviteRequest.java`, `InviteResponse.java`, `AcceptInviteResponse.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/orgs/MembersController.java` (add `DELETE /{userId}`)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/orgs/MemberRemovalService.java`, `RemoveMemberResponse.java`
- Modify: `backend/common/src/main/java/dev/emitkit/common/error/ErrorCode.java` (add `GONE(410)`)
- Modify: `frontend/src/lib/api/appError.ts` (add `"GONE"` to `ERROR_CODES`), `frontend/src/lib/api/errorMessages.ts` (a message for `GONE`: "This link has expired or was already used."), `frontend/src/lib/api/client.test.ts` (the pinned list and its count grow by one: it says "22" today, and other v2 tickets add codes too, so update whatever the file says at merge time). The frontend pins the backend's code list, so the new code must land in the same PR
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/jobs/EncryptedColumns.java` (register `org_invites.token_enc`; the rewrap job already skips NULL values)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/INV01SchemaIT.java` (extends `PostgresIT`), `backend/api-app/src/test/java/dev/emitkit/api/invites/INV01InvitesIT.java`, `backend/api-app/src/test/java/dev/emitkit/api/orgs/INV01MemberRemovalIT.java`
- Modify (test): `backend/api-app/src/test/java/dev/emitkit/api/orgs/OrgSyncServiceTest.java` (add the pin tests)

## Interfaces

- **Consumes:**
  - [FLAG-01](FLAG-01-feature-flags.md): `FeatureFlag.INVITES`, `@RequiresFlag` (only on routes with `{orgId}`; any other non-global route fails the startup check unless it has exactly one variable `FlagOrgResolver` knows), `FeatureFlags.isEnabled(flag, orgId)`.
  - [AUD-01](AUD-01-audit-core.md): `@Audited(action, targetType, target, org, metadata)` on service methods (`org` is required). Actions `member.invite`, `member.remove`.
  - [NTF-01](NTF-01-outbox-relay.md): `DomainEventPublisher.publish(DomainEvent)` (MANDATORY, in the caller's transaction) and the record `InviteCreated(String id, String orgId, Instant occurredAt, String inviteId, String email, String role, String invitedByUserId, Instant expiresAt)`.
  - Existing: `OrgAccessService.require`, `Membership`, `Permission.MEMBER_ROLE_EDIT`, `OrgMemberRepository` (`countByOrgIdAndRole`), `OrganizationRepository.findByIdForUpdate`, `SecretCipher` (`encrypt(plaintext, SecretContext)`), `SecretContext(table, column, rowId)`, `UserRepository`, `OrgSyncService`, `VcsProvider.forProject(userId, RateLimitPolicy.INTERACTIVE).listOrgs()`.
- **Produces:**
  - Table `org_invites` (below). Entity `dev.emitkit.domain.OrgInvite extends BaseEntity`. Repository `OrgInviteRepository` with `Optional<OrgInvite> findByTokenHash(String)`, `List<OrgInvite> findByOrgIdAndAcceptedAtIsNullOrderByCreatedAtDesc(String)`, `boolean existsByOrgIdAndEmailAndAcceptedAtIsNull(String, String)`, `Optional<OrgInvite> findByIdForUpdate(String)` (`@Lock(PESSIMISTIC_WRITE)`).
  - `ErrorCode.GONE(410)`: used for an expired or already-accepted invite.
  - Event: `new InviteCreated(Ids.newUlid(), orgId, Instant.now(), inviteId, email, role.name(), invitedByUserId, expiresAt)`, type string `InviteCreated` in the outbox. The payload carries **no token and no `tokenEnc`**. The raw token is stored only as `token_hash` (lookup) and `token_enc = SecretCipher.encrypt(rawToken, new SecretContext("org_invites", "token_enc", inviteId))`. [INV-02](INV-02-invite-email.md) loads the invite by `inviteId` and decrypts `token_enc` with the same context. Accept sets `token_enc` to NULL; cancel deletes the row.
  - Endpoints. All behind `INVITES` (404 when off).

| Method & path | Permission | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/orgs/{orgId}/invites` | MEMBER_ROLE_EDIT | none | 200 `InviteResponse[]` (pending only, newest first) | 403 non-admin; 404 non-member |
| `POST /api/v1/orgs/{orgId}/invites` | MEMBER_ROLE_EDIT | `CreateInviteRequest` | 201 `InviteResponse` | 400 `VALIDATION_FAILED` (bad email or role); 409 `CONFLICT` (a pending invite for that email exists) |
| `POST /api/v1/invites/{iid}/resend` | MEMBER_ROLE_EDIT | none | 200 `InviteResponse` | 410 `GONE` (already accepted); 404 unknown, non-member, or flag off for the invite's org |
| `DELETE /api/v1/invites/{iid}` | MEMBER_ROLE_EDIT | none | 204 | 409 `CONFLICT` (already accepted); 404 |
| `POST /api/v1/invites/{token}/accept` | authenticated session (not a permission) | none | 200 `AcceptInviteResponse` | 401 `UNAUTHENTICATED` (no session); 404 `NOT_FOUND` (unknown token); 410 `GONE` (expired or already accepted); 409 `CONFLICT` (already a member of the org) |
| `DELETE /api/v1/orgs/{orgId}/members/{userId}` | MEMBER_ROLE_EDIT | none | 200 `RemoveMemberResponse` | 400 `VALIDATION_FAILED` "An organization needs at least one admin" (last admin; the same code and text the v1 role-change rule in `MembersController` returns); 404 (not a member) |

  **Flag checks.** `@RequiresFlag(FeatureFlag.INVITES)` goes only on the routes with `{orgId}` (list, create, member DELETE). The `/invites/{iid}/…` and `/invites/{token}/accept` routes have no `{orgId}`, and neither `{iid}` nor `{token}` is in `FlagOrgResolver`, so the FLAG-01 startup check would fail on them. Those three methods carry no `@RequiresFlag`; the service loads the invite and calls `featureFlags.isEnabled(INVITES, invite.getOrgId())`, throwing `AppException(NOT_FOUND)` when it is off. An unknown token and a flag-off org give the same 404.

  - `CreateInviteRequest` JSON: `{"email": "string, valid email, max 255, stored lower-case", "role": "ADMIN|EDITOR|VIEWER"}`.
  - `InviteResponse` JSON: `{"id": "...", "email": "...", "role": "EDITOR", "invitedByLogin": "alice", "createdAt": "ISO instant", "expiresAt": "ISO instant", "expired": false}`. Never the token or its hash.
  - `AcceptInviteResponse` JSON: `{"orgId": "...", "role": "EDITOR"}`.
  - `RemoveMemberResponse` JSON: `{"willReturnOnSync": true}`. `true` only when the member has `role_source = SYNC` and GitHub still lists the org for that user. `false` for a `MANUAL` member.
  - Audit: `member.invite` (`targetType = "invite"`, `target = "#result.id"`, `org = "#orgId"`, `metadata = "{role: #request.role()}"`; no token and no email in metadata). `member.remove` (`targetType = "member"`, `target = "#targetUserId"`, `org = "#orgId"`, metadata `{"roleSource": "SYNC|MANUAL"}`).

**Table** (`V15__org_invites.sql`):

```sql
CREATE TABLE org_invites (
    id           varchar(26)  PRIMARY KEY,
    org_id       varchar(26)  NOT NULL REFERENCES organizations (id),
    email        varchar(255) NOT NULL,
    role         varchar(16)  NOT NULL CONSTRAINT org_invites_role_check
                     CHECK (role IN ('ADMIN', 'EDITOR', 'VIEWER')),
    token_hash   varchar(64)  NOT NULL UNIQUE,
    token_enc    text,                                  -- NULL once accepted
    invited_by   varchar(26)  NOT NULL REFERENCES users (id),
    created_at   timestamptz  NOT NULL,
    expires_at   timestamptz  NOT NULL,
    accepted_at  timestamptz,
    accepted_by  varchar(26)  REFERENCES users (id)
);
CREATE INDEX org_invites_org_id_idx ON org_invites (org_id, created_at DESC);
```

`token_enc` is a column the spec does not list. It exists so that resend and the email in [INV-02](INV-02-invite-email.md) can reach the raw token without storing it in plaintext. It is nullable: `accept` clears it, so an accepted invite holds no recoverable token. Register it in `EncryptedColumns.ALL` as `new EncryptedColumn("org_invites", "token_enc", "id")`. Note both in the PR.

## Tasks

### Task 1: Migration V15 + entity + repository

- [ ] **Step 1: Write the failing test**

```java
// INV01SchemaIT extends PostgresIT
@Test void tokenHash_isUnique() { }
@Test void roleCheck_rejectsUnknownRole() { }   // role 'OWNER' → constraint violation
@Test void findByTokenHash_returnsRow() { }
@Test void pendingList_excludesAccepted_andOrdersNewestFirst() { }
@Test void existsPending_isFalseOnceAccepted() { }
@Test void tokenEnc_nullable_afterAccept() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*INV01SchemaIT'`

- [ ] **Step 3: Implement**

  - `V15__org_invites.sql` exactly as in the table above.
  - `OrgInvite extends BaseEntity`. Constructor `OrgInvite(String id, String orgId, String email, Role role, String tokenHash, String tokenEnc, String invitedBy, Instant createdAt, Instant expiresAt)`. `id` is passed in by the caller so the encryption context can use it. Methods: `accept(String userId, Instant now)` (also sets `tokenEnc` to null), `renew(Instant expiresAt)`, `isExpired(Instant now)`, `isAccepted()`. `getTokenEnc()` is `@Nullable`. Getters for every column.
  - `OrgInviteRepository` with the methods in Produces. `findByIdForUpdate` uses `@Lock(LockModeType.PESSIMISTIC_WRITE)` and `@Query`, the same shape as `OrganizationRepository.findByIdForUpdate`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests '*INV01SchemaIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): V15__org_invites schema and entity"`

### Task 2: Invite service and endpoints (create, list, resend, cancel, accept)

- [ ] **Step 1: Write the failing test**

```java
// INV01InvitesIT (with GreenMail not needed here: INV-02 sends the email)
@Test void create_storesHashAndEncryptedToken_notPlaintext() {
  // response has no token; rawToken = cipher.decrypt(row.token_enc, SecretContext("org_invites","token_enc",id));
  // row.token_hash == sha256(rawToken); row.token_enc != rawToken; no column equals rawToken
}
@Test void create_publishesInviteCreatedInSameTransaction() {
  // outbox_events row type 'InviteCreated'; payload.data keys == {inviteId, email, role, invitedByUserId, expiresAt};
  // data.inviteId == response id; the payload text contains neither rawToken nor row.token_enc
}
@Test void create_email_isLowercased() { }
@Test void create_invalidEmail_returns400() { }
@Test void create_duplicatePending_returns409() { }
@Test void create_expiredPendingForSameEmail_isReplaced() {
  // an expired pending invite for the same email is deleted first; create returns 201
}
@Test void create_expiresIn7Days() { }   // expiresAt - createdAt == 7 days exactly
@Test void create_writesMemberInviteAudit_withoutTokenOrEmail() { }
@Test void resend_pending_emitsInviteCreatedAgain_sameToken() { }
@Test void resend_expired_renewsExpiry() { }
@Test void resend_accepted_returns410() { }
@Test void cancel_deletesRow_returns204() { }
@Test void cancel_accepted_returns409() { }
@Test void accept_createsManualMember() {
  // org_members row: role = invite role, role_source = 'MANUAL'; invite.accepted_at and accepted_by set;
  // invite.token_enc IS NULL
}
@Test void accept_response_has_orgId_and_role() { }
@Test void accept_unknownToken_returns404() { }
@Test void accept_expired_returns410() { }
@Test void accept_alreadyAccepted_returns410() { }
@Test void acceptedInvite_cannotBeReused() { }
@Test void accept_alreadyMember_returns409_andInviteStaysPending() { }
@Test void accept_emailNeedNotMatchGitHubEmail() {
  // invite to a@x.dev; accepted by a user whose GitHub email is b@y.dev → 200
}
@Test void accept_twoConcurrentAccepts_oneWins() {
  // two threads accept the same token; one 200, one 410 (row lock)
}
@Test void adminOnly_createAndCancel_returns403ForEditor() { }
@Test void flagOff_returns404() { }                       // every route, including resend, cancel and accept
@Test void flagOnForAllowlistedOrgOnly_resendAndAccept_work() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*INV01InvitesIT'`

- [ ] **Step 3: Implement**

  - `ErrorCode.GONE(410)` in `common`, and `"GONE"` in the frontend `ERROR_CODES`, `errorMessages.ts` and the pinned list in `client.test.ts` (run `cd frontend && pnpm vitest run src/lib/api` with Node 22).
  - `EncryptedColumns.ALL`: add the `org_invites.token_enc` entry.
  - `InviteToken` (utility): `static String generate()` returns 32 random bytes from `SecureRandom`, base64url without padding (43 chars). `static String hash(String raw)` returns lowercase hex SHA-256.
  - `InviteService`:
    - `@Transactional @Audited(action = "member.invite", targetType = "invite", target = "#result.id", org = "#orgId", metadata = "{role: #request.role()}") InviteResponse create(String orgId, String invitedBy, CreateInviteRequest request)`. Normalise the email with `toLowerCase(Locale.ROOT)`. Delete any expired pending invite for the same email. If a pending invite still exists, throw `AppException(CONFLICT, "an invite for this email is already pending")`. Generate `id = Ids.newUlid()` and the raw token. Build the row with `tokenHash = InviteToken.hash(raw)` and `tokenEnc = cipher.encrypt(raw, new SecretContext("org_invites", "token_enc", id))`. Set `expiresAt = now + 7 days`. Publish `InviteCreated` (no token in it).
    - `resend(String inviteId)`: `@Transactional`. Load with `findById` (404 when missing), check the flag for the invite's org (404 when off), then `orgAccess.require(orgId, MEMBER_ROLE_EDIT)`. Accepted → 410 GONE. Expired → `renew(now + 7 days)`. Publish a new `InviteCreated` (new event id) for the same invite. The stored `token_enc` is unchanged, so the link does not change. Not audited.
    - `cancel(String inviteId)`: flag check for the invite's org, admin check, then accepted → 409 CONFLICT, otherwise delete.
    - `accept(String rawToken, String userId)`: `@Transactional`. Look up by `InviteToken.hash(rawToken)` (unknown → 404), check the flag for the invite's org (404 when off). Lock with `findByIdForUpdate`. Accepted → 410. Expired → 410. If `orgMembers.findById(new OrgMemberId(orgId, userId))` exists → 409 CONFLICT. Otherwise save `OrgMember(orgId, userId, role, RoleSource.MANUAL)` and call `invite.accept(userId, now)`. Return `AcceptInviteResponse`.
    - `list(orgId)`: calls `findByOrgIdAndAcceptedAtIsNullOrderByCreatedAtDesc`. `expired` is computed from `expiresAt < now`. `invitedByLogin` comes from `UserRepository`.
  - `InvitesController` with the routes from the table. `@RequiresFlag(FeatureFlag.INVITES)` on the two `/orgs/{orgId}/invites` methods only (see **Flag checks**). `accept` takes the session user through `OrgAccessService.currentUserId()`. The accept path is not in TOK-02's token allowlist, so once TOK-02 lands an API token gets 403 there (with no token support in the filter yet it is a 401). Make sure the raw token is never logged: no log line in `InviteService` or `InvitesController` includes the path or the token. The app has no access log today, so there is nothing else to mask.
  - Note the `create` audit target: `#result.id` is the invite id.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*INV01InvitesIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): invite create, resend, cancel and accept behind INVITES"`

### Task 3: Member removal (MembersController DELETE)

- [ ] **Step 1: Write the failing test**

```java
// INV01MemberRemovalIT
@Test void removeSyncMember_stillInGitHubOrg_returnsWillReturnOnSyncTrue() { }
@Test void removeSyncMember_notInGitHubOrg_returnsWillReturnOnSyncFalse() { }
@Test void removeSyncMember_gitHubLookupFails_returnsWillReturnOnSyncTrue() {
  // listOrgs throws (VcsAuthException, VcsServerException, or any RuntimeException) → 200 and willReturnOnSync true
}
@Test void removeManualMember_returnsWillReturnOnSyncFalse() { }
@Test void removeLastAdmin_returns400_validationFailed() { }   // detail "An organization needs at least one admin"
@Test void removeMember_flagOff_404_v1PatchStillWorks() { }
@Test void removeAdmin_whenAnotherAdminExists_succeeds() { }
@Test void removeMember_requiresAdmin_returns403() { }
@Test void removeNonMember_returns404() { }
@Test void removeMember_writesMemberRemoveAudit() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*INV01MemberRemovalIT'`

- [ ] **Step 3: Implement**

  - `MemberRemovalService` has two public methods, so the transactional one is called through the Spring proxy (a call from inside the same class would skip `@Transactional` and `@Audited`). The controller calls them in order:
    1. `boolean willReturnOnSync(String orgId, String targetUserId)`, no transaction: `orgAccess.require(orgId, MEMBER_ROLE_EDIT)`, read the target `OrgMember` (404 when absent). `MANUAL` → `false`. `SYNC` → call `vcsProvider.forProject(targetUserId, RateLimitPolicy.INTERACTIVE).listOrgs()` and return whether any `VcsOrg.id()` equals the org's `vcsOrgId`. Any `RuntimeException` (the VCS errors extend `AppException` or `TransientException`; there is no `VcsException`) gives `true` and logs WARN with the org and user ids. Never hold a transaction across the network call. `OrgSyncService` does the same.
    2. `@Transactional @Audited(action = "member.remove", targetType = "member", target = "#targetUserId", org = "#orgId", metadata = "{roleSource: #result}") String remove(String orgId, String targetUserId)`: `organizations.findByIdForUpdate(orgId)`, `orgAccess.require(orgId, MEMBER_ROLE_EDIT)` again, re-read the member (404 when gone), and check the last-admin rule. If the target is `ADMIN` and `countByOrgIdAndRole(orgId, ADMIN) == 1`, throw `AppException(ErrorCode.VALIDATION_FAILED, "An organization needs at least one admin")`, the same as `MembersController.updateMemberRole`. Delete the row and return its `roleSource` name.
    3. The controller returns `RemoveMemberResponse(willReturnOnSync)`.
  - `MembersController`: add `@DeleteMapping("/{userId}")` with `@ResponseStatus(OK)`, delegating to `MemberRemovalService`. Keep the existing `PATCH`. Do not put `@RequiresFlag` on the class. Put `@RequiresFlag(FeatureFlag.INVITES)` on this one method (the route has `{orgId}`), so the v1 PATCH is unaffected.
  - Self-removal is allowed when the caller is not the last admin.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*INV01MemberRemovalIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): admin member removal with willReturnOnSync"`

### Task 4: Pin invited members against org sync, OpenAPI and client

- [ ] **Step 1: Write the failing test**

```java
// Added to OrgSyncServiceTest (existing class; existing tests manualRoleIsNotOverwritten and
// removedFromGitHubOrg_loseSyncMembership_keepManual already cover MANUAL rows created by hand)
@Test void invitedMember_keptWhenGitHubOrgIsNotReturned() {
  // OrgMember(role=EDITOR, source=MANUAL) created by accept; GitHub returns no orgs → row still exists
}
@Test void invitedMember_roleNotOverwrittenBySync() {
  // invited as VIEWER; GitHub says owner → role stays VIEWER, source stays MANUAL
}
// OpenApi
@Test void openApi_documentsInviteEndpoints() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*OrgSyncServiceTest'`

  The two sync tests should pass already, because `OrgSyncService` keeps `MANUAL` rows. They are pins: they guard against a future change to sync. Confirm they fail if you flip `RoleSource` in the fixture to `SYNC`.

- [ ] **Step 3: Implement**

  - Add the two pin tests. Do not change `OrgSyncService`.
  - Run `scripts/export-openapi.sh`, then `cd frontend && pnpm gen:api`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*OrgSyncServiceTest' --tests '*OpenApiSnapshotTest'`

- [ ] **Step 5: Commit**: `git commit -m "test(api): pin invited members against org sync; export OpenAPI"`

---

## Done when

- [ ] All tasks above are committed on `ticket/inv-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `INVITES` and on when the flag is on.
- [ ] `plaintextShownOnlyOnCreate`-style checks hold: no raw token in the DB, the outbox, the responses or the audit rows.
- [ ] PR description lists what this ticket **Produces** (`OrgInvite`, the `InviteCreated` payload, `ErrorCode.GONE`, the endpoints above) so INV-02 and INV-03 can start.
