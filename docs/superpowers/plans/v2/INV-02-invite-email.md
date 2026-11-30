# INV-02 · Invite email delivery

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Send the invite email, with the accept link `{EMITKIT_PUBLIC_URL}/invite/{token}`, whenever an `InviteCreated` event is dispatched, including resends.

**Lane:** API · **Depends on:** [INV-01](INV-01-invites-backend.md), [NTF-04](NTF-04-notification-dispatcher-email.md) · **Size budget:** ~300 changed lines (hard limit 1000) · **Branch:** `ticket/inv-02`

**Spec:** v2 §4.2 (email goes through the notification service) · **Flag:** `INVITES`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/notifications/InviteEmailHandler.java` (next to the NTF-04 dispatcher; NTF-04 owns the package)
- Create: `backend/worker-app/src/main/resources/templates/email/invite.html` (Thymeleaf)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/notifications/INV02InviteEmailIT.java` (GreenMail), `backend/worker-app/src/test/java/dev/emitkit/worker/notifications/InviteEmailHandlerTest.java`
- Modify: the NTF-04 dispatcher's event routing (one branch for `InviteCreated`, see Task 2)

Note: the Lane is API as the brief says. The code runs in worker-app because NTF-04 sends email there.

## Interfaces

- **Consumes:**
  - [INV-01](INV-01-invites-backend.md): the `InviteCreated` event with components `inviteId, orgId, email, role, invitedByUserId, expiresAt, tokenEnc`. The `tokenEnc` ciphertext was made with `new SecretContext("org_invites", "token_enc", inviteId)`.
  - [NTF-04](NTF-04-notification-dispatcher-email.md): the dispatcher, the `NotificationSender` SPI and `EmailSender` (Spring Mail). Use NTF-04's exact send signature.
  - `SecretCipher.decrypt(String, SecretContext)` (existing, `dev.emitkit.common.secret`).
  - `OrganizationRepository` and `UserRepository` (existing, `dev.emitkit.domain`), to load the org name and the inviter login.
  - `emitkit.public-url` (existing property in `api-app/.../application.yml`; the worker reads the same key from its own `application.yml`, add it there if missing).
- **Produces:**
  - Email. Subject `Invitation to join {orgName} on EmitKit`. The body has the org name, the inviter's login, the role, the expiry date, and the accept link `{publicUrl}/invite/{rawToken}` (trailing slash removed from `publicUrl`).
  - `InviteEmailHandler.handle(InviteCreated event)`. It sends one email to `event.email()` and does nothing else. It is not subject to org rules or mutes.
  - Log lines contain the invite id and the org id only, never the token, the link or the email address.

## Tasks

### Task 1: Decrypt the token and build the accept link

- [ ] **Step 1: Write the failing test**

```java
// InviteEmailHandlerTest (unit, fake SecretCipher that returns the plaintext it was given)
@Test void acceptLink_usesPublicUrlAndRawToken() {
  // publicUrl "https://emitkit.example/" + raw "abc_DEF-123" → "https://emitkit.example/invite/abc_DEF-123"
}
@Test void decryptUsesInviteRowContext() {
  // verify cipher.decrypt(tokenEnc, new SecretContext("org_invites", "token_enc", inviteId))
}
@Test void decryptFailure_throwsForRetry_andLogsNoToken() {
  // cipher throws → handler rethrows (so NTF-04 retries), log output contains no raw token
}
@Test void unknownOrg_throwsForRetry() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*InviteEmailHandlerTest'`

- [ ] **Step 3: Implement**

  - `InviteEmailHandler` (`@Component`): constructor takes `SecretCipher`, `EmailSender`, `OrganizationRepository`, `UserRepository`, `TemplateEngine` (Thymeleaf), and `@Value("${emitkit.public-url}") String publicUrl`.
  - `handle(InviteCreated e)`: decrypt `tokenEnc` with `SecretContext("org_invites", "token_enc", e.inviteId())`. Build the link with `publicUrl.replaceAll("/+$", "") + "/invite/" + raw`. Load the org and the inviter. Render the template and send through `EmailSender`.
  - On any failure, rethrow. NTF-04's retry policy (3 attempts) handles the retry. Never catch and log the token.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*InviteEmailHandlerTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): invite email handler decrypts token and builds accept link"`

### Task 2: Template, routing bypass, GreenMail integration test

- [ ] **Step 1: Write the failing test**

```java
// INV02InviteEmailIT (GreenMail SMTP, Postgres, Rabbit test config from NTF-04)
@Test void inviteCreated_sendsEmailWithAcceptLink() {
  // publish InviteCreated via DomainEventPublisher in an api-app-like transaction; GreenMail receives one message
  // to the invitee; body contains https://…/invite/ and the raw token; subject matches
}
@Test void resend_sendsAgain() {
  // a second InviteCreated with the same inviteId → a second message, same link
}
@Test void inviteCreated_ignoresOrgRulesAndMutes() {
  // org has no rules; a user mutes the project; invitee is not a user → email still sent
}
@Test void duplicateDelivery_sendsOnce() {
  // the same event id delivered twice (NTF-04 dedupe) → one message
}
@Test void inviteEmail_neverLogsToken() {
  // captured log output does not contain the raw token
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*INV02InviteEmailIT'`

- [ ] **Step 3: Implement**

  - `invite.html` (Thymeleaf): plain sentences. Variables: `orgName`, `inviterLogin`, `role`, `acceptUrl`, `expiresAt` (formatted UTC date). One link. Add a text alternative for the link.
  - NTF-04's dispatcher: add one branch. When the event is `InviteCreated`, call `InviteEmailHandler.handle` and skip rule matching and mute checks. Keep dedupe by event id, which NTF-04 already does.
  - Do not add the invite email to `notification_channels`. It goes only to the invitee.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*INV02InviteEmailIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): send invite email via notification dispatcher"`

---

## Done when

- [ ] All tasks above are committed on `ticket/inv-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `INVITES` and on when the flag is on. With the flag off, no `InviteCreated` event is written (INV-01 guards it), so nothing is sent.
- [ ] PR description lists what this ticket **Produces** (the invite email, the accept-link format `/invite/{token}`) so E2E-02 can start.
