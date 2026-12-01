# INV-02 · Invite email delivery

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Send the invite email, with the accept link `{web base URL}/invite/{token}`, whenever an `InviteCreated` event is consumed, including resends. The email goes straight to the invitee through NTF-04's direct-handler hook, never through org rules or mutes.

**Lane:** API · **Depends on:** [INV-01](INV-01-invites-backend.md), [NTF-04](NTF-04-notification-dispatcher-email.md) · **Size budget:** ~300 changed lines (hard limit 1000) · **Branch:** `ticket/inv-02`

**Spec:** v2 §4.2 (email goes through the notification service) · **Flag:** `INVITES`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/notify/InviteEmailHandler.java` (in the package where NTF-04 puts the dispatcher, deliverer and `EmailSender`)
- Create: `backend/worker-app/src/main/resources/templates/email/invite.html` (Thymeleaf; NTF-04 adds the Thymeleaf and Mail starters)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/notify/InviteEmailHandlerTest.java` (unit), `backend/worker-app/src/test/java/dev/emitkit/worker/notify/INV02InviteEmailIT.java` (GreenMail; same container setup as `NTF04DispatcherIT`)
- Modify: none in NTF-04's files. The hook is NTF-04's `DirectNotificationHandler`; this ticket only adds an implementation, which Spring injects into the dispatcher and the deliverer.

Note: the Lane is API as the brief says. The code runs in worker-app because NTF-04 sends email there.

## Interfaces

- **Consumes:**
  - [INV-01](INV-01-invites-backend.md): table `org_invites` and entity `dev.emitkit.domain.OrgInvite` (getters `getId()`, `getOrgId()`, `getEmail()`, `getRole()`, `getInvitedBy()`, `getExpiresAt()`, `getTokenEnc()` nullable, `isAccepted()`, `isExpired(Instant)`), `OrgInviteRepository.findById`. Token encryption context `new SecretContext("org_invites", "token_enc", inviteId)`.
  - [NTF-01](NTF-01-outbox-relay.md): the record `InviteCreated(String id, String orgId, Instant occurredAt, String inviteId, String email, String role, String invitedByUserId, Instant expiresAt)`. The event carries **no token**: this handler loads the invite row by `inviteId` and decrypts `token_enc`. The email address and expiry used in the message come from the row, not from the event.
  - [NTF-04](NTF-04-notification-dispatcher-email.md), package `dev.emitkit.worker.notify`: `DirectNotificationHandler { boolean supports(DomainEvent); void send(DomainEvent) }`, `EmailSender.sendHtml(List<String> to, String subject, String html)`, `TransientSendException`, `PermanentSendException`. The dispatcher publishes a direct job for any event a handler `supports` before it checks `NOTIFICATIONS`; the deliverer claims the event id (`emitkit:notif:claim:{eventId}:direct`), calls `send`, and retries any non-`PermanentSendException` up to 3 times (2 s, 10 s, 60 s). A resend writes a new `InviteCreated` with a new event id, so it is sent again; a redelivery of the same event id is not.
  - `FeatureFlags.isEnabled(FeatureFlag.INVITES, orgId)` ([FLAG-01](FLAG-01-feature-flags.md); the worker has the bean).
  - Existing: `SecretCipher.decrypt(String, SecretContext)` (`dev.emitkit.common.secret`), `OrganizationRepository`, `UserRepository` (`dev.emitkit.domain`), Thymeleaf `TemplateEngine`, `@Value("${emitkit.web.base-url}")` (already in the worker's `application.yml`, default `http://localhost:5173`).
- **Produces:**
  - `InviteEmailHandler implements DirectNotificationHandler`, a `@Component`. `supports(e)` is `e instanceof InviteCreated`.
  - Email. Subject `Invitation to join {orgName} on EmitKit` (org name with CR and LF replaced by spaces). The body has the org name, the inviter's login, the role, the expiry date (UTC), and the accept link `{webBaseUrl}/invite/{rawToken}` (trailing slashes of `webBaseUrl` removed). One message, to `invite.email` only.
  - `send` rules, in order:
    1. `INVITES` off for `event.orgId()`: return without sending.
    2. Invite row missing, or `row.getOrgId()` differs from `event.orgId()`: return (INFO log with the invite id). A cancelled invite sends nothing.
    3. Row accepted, expired, or `token_enc` null: return (INFO log). Resending an expired invite renews it in INV-01 before the event is written, so this only covers a race.
    4. Decrypt the token, build the link, render, `emailSender.sendHtml(List.of(row.getEmail()), subject, html)`. Any exception propagates unchanged so NTF-04 retries; the handler never wraps it in a message that contains the token, the link or the address.
  - Log lines contain the invite id and the org id only, never the token, the link or the email address.
  - The link base is `emitkit.web.base-url`, not `emitkit.public-url`. The brief names `EMITKIT_PUBLIC_URL`, but that key is the API's webhook address (a tunnel URL in local dev); the invite page is a SPA route. In the prod compose file both are the same host. NTF-04 adds `EMITKIT_WEB_BASE_URL` to the worker's environment.

## Tasks

### Task 1: Handler logic (unit)

- [ ] **Step 1: Write the failing test**

```java
// InviteEmailHandlerTest (unit; fake SecretCipher, in-memory fakes for the repositories, recording EmailSender)
@Test void supports_onlyInviteCreated() { }
@Test void acceptLink_usesWebBaseUrlAndRawToken() {
  // webBaseUrl "https://emitkit.example/" + raw "abc_DEF-123" -> "https://emitkit.example/invite/abc_DEF-123"
}
@Test void decryptUsesInviteRowContext() {
  // cipher.decrypt(row.tokenEnc, new SecretContext("org_invites", "token_enc", inviteId))
}
@Test void recipientIsTheRowEmail_notTheEventField() {
  // event.email() differs from row.email: the message goes to row.email only
}
@Test void subject_hasOrgName_andNoLineBreaks() { }
@Test void flagOff_sendsNothing() { }
@Test void inviteRowMissing_sendsNothing() { }        // cancelled invite
@Test void inviteOfAnotherOrg_sendsNothing() { }      // row.orgId != event.orgId
@Test void acceptedInvite_sendsNothing() { }
@Test void expiredInvite_sendsNothing() { }
@Test void decryptFailure_propagates_andLogsNoToken() {
  // cipher throws -> send rethrows the same exception; captured log contains neither the ciphertext nor any token text
}
@Test void sendFailure_propagatesUnchanged() { }      // EmailSender throws TransientSendException -> same instance rethrown
@Test void unknownOrg_throwsForRetry() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*InviteEmailHandlerTest'`

- [ ] **Step 3: Implement**

  - `InviteEmailHandler`: constructor takes `SecretCipher`, `EmailSender`, `OrgInviteRepository`, `OrganizationRepository`, `UserRepository`, `FeatureFlags`, `TemplateEngine`, and `@Value("${emitkit.web.base-url}") String webBaseUrl`. Implement the `send` rules above. Use `event instanceof InviteCreated e`; any other event type throws `IllegalArgumentException`.
  - Build the link with `webBaseUrl.replaceAll("/+$", "") + "/invite/" + raw`. Load the org name and the inviter's login (`row.getInvitedBy()`).
  - Render with `templateEngine.process("email/invite", ctx)`; the `Context` variables are `orgName`, `inviterLogin`, `role`, `acceptUrl`, `expiresAt` (a `yyyy-MM-dd HH:mm 'UTC'` string).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*InviteEmailHandlerTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): invite email handler decrypts token and builds accept link"`

### Task 2: Template and GreenMail integration test

- [ ] **Step 1: Write the failing test**

```java
// INV02InviteEmailIT: same @SpringBootTest properties, @ActiveProfiles("test"), Postgres, RabbitMQ, Redis containers
// and GreenMail as NTF04DispatcherIT. `emitkit.vault.cipher=local`, INVITES enabled with
// UPDATE feature_flags SET enabled = true WHERE key = 'INVITES'. The test seeds an org, an inviter and an
// org_invites row whose token_enc it made with SecretCipher, then publishes
// DomainEventCodec.toJson(new InviteCreated(...)) to emitkit.events with routing key "InviteCreated".
@Test void inviteCreated_sendsEmailWithAcceptLink() {
  // GreenMail receives exactly one message, to the invitee; subject "Invitation to join <org> on EmitKit";
  // the HTML body contains "<webBaseUrl>/invite/<raw token>", the inviter login, the role and the expiry date
}
@Test void resend_sendsAgain() {
  // a second InviteCreated with a new event id and the same inviteId -> a second message, same link
}
@Test void inviteCreated_ignoresOrgRulesAndMutes() {
  // NOTIFICATIONS off, no rules, a user who muted every project: the email is still sent
}
@Test void duplicateDelivery_sendsOnce() {
  // the same event id published twice -> one message (NTF-04's claim)
}
@Test void transientSmtpFailure_isRetried_thenSent() { }   // GreenMail stopped for the first attempt, started within the 2 s retry window
@Test void cancelledInvite_sendsNothing() { }               // row deleted before the event is consumed
@Test void inviteEmail_neverLogsTokenOrAddress() {
  // captured log output contains neither the raw token nor the invitee address
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*INV02InviteEmailIT'`

- [ ] **Step 3: Implement**

  - `invite.html` (Thymeleaf): plain sentences. `th:text` for every variable, one `<a th:href="${acceptUrl}">` with the same URL printed as text, no script. Variables as in Task 1.
  - No change to the dispatcher or the deliverer: NTF-04's `List<DirectNotificationHandler>` injection picks the handler up. If `INV02InviteEmailIT` shows the event is not delivered, check that the handler is in the worker's component-scanned package (`dev.emitkit.worker`).
  - The invite email is not stored in `notification_channels` and never reads `notification_mutes`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*INV02InviteEmailIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): send invite email through the notification direct handler"`

---

## Done when

- [ ] All tasks above are committed on `ticket/inv-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `INVITES` and on when the flag is on. With the flag off, INV-01 writes no `InviteCreated`, and the handler also checks the flag, so nothing is sent.
- [ ] PR description lists what this ticket **Produces** (the invite email, the accept-link format `{web base URL}/invite/{token}`, and that it uses `emitkit.web.base-url`) so E2E-02 can start.
