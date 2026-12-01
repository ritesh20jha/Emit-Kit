# E2E-02 · E2E: tokens, invites, audit, notifications, analytics, health

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prove the team, notification, analytics and ops features end to end on the parity stack: an API token and its rate limit, an invite accepted by a second user, the audit log and its CSV export, Slack and email on a failed run with a live bell, the analytics page, the admin health page with a DLQ requeue, and a flag-off 404.

**Lane:** WEB · **Depends on:** [TOK-02](TOK-02-token-auth-filter.md), [TOK-03](TOK-03-web-tokens.md), [INV-02](INV-02-invite-email.md), [INV-03](INV-03-web-invites.md), [AUD-02](AUD-02-audit-v1-actions.md), [AUD-04](AUD-04-web-audit.md), [NTF-02](NTF-02-emit-v1-events.md), [NTF-05](NTF-05-slack-discord-senders.md), [NTF-07](NTF-07-web-notification-settings.md), [NTF-08](NTF-08-web-notification-bell.md), [ANL-04](ANL-04-web-analytics.md), [HLT-04](HLT-04-web-admin-health.md) · **Size budget:** ~800 changed lines (hard limit 1000; keep fixtures compact) · **Branch:** `ticket/e2e-02`

**Spec:** v2 §1 exit criteria 2 and 3 · **Flag:** every v2 flag on for the suite; the flag-off test flips one flag and restores it

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Review focus 3 applies to the token test: the plaintext token appears once, in the copy dialog.

---

## Files

- Create: `frontend/e2e/parity/v2/support/flags.ts` (flip a flag through SQL and wait for `/api/v1/me` to show it, Task 2)
- Create: `frontend/e2e/parity/v2/support/mail.ts` (read GreenMail messages, extract the invite token)
- Create: `frontend/e2e/parity/v2/support/slack.ts` (read the Slack mock's journal)
- Create: `frontend/e2e/parity/v2/support/invitee.ts` (`addInviteeIdentity()`: a third GitHub identity that belongs to no org, `invitee-e2e` id 1003, address `invitee@e2e.test`; `signInAsInvitee(browser)`)
- Create: `frontend/e2e/parity/v2/team.spec.ts`, `invites.spec.ts`, `notifications.spec.ts`, `analytics.spec.ts`, `health.spec.ts`, `flags.spec.ts`
- Create: `deploy/compose/e2e/slack-mock/mappings/incoming-webhook.json` (`POST /services/T0/B0/e2e` → 200 `ok`)
- Modify: `deploy/compose/docker-compose.e2e.yml` (services `greenmail`, `slack-mock`; api and worker env; `SPRING_PROFILES_ACTIVE: prod,e2e` on both if E2E-01 has not set it; service `rabbitmq` switched to the management image with `127.0.0.1:15672` published, used only by the health spec to seed a DLQ message)
- Modify: `deploy/compose/e2e.sh` (enable every v2 flag after health, if E2E-01 has not already added it)
- Modify: `frontend/e2e/parity/support/db.ts` (add `execSql`, if E2E-01 has not already added it; the same function either way)
- Modify: the Slack/Discord webhook URL validator from NTF-03 (find it with `grep -rn "hooks.slack.com" backend`), for the test allowlist in Task 1
- Create: `backend/api-app/src/main/java/dev/emitkit/api/config/WebhookTestHostsGuard.java` (fails startup outside the `e2e` profile; NTF-04's worker senders read the same property, so give the worker the same guard in `backend/worker-app/src/main/java/dev/emitkit/worker/config/`)
- Test: tests in that validator's existing test class (`backend/api-app/src/test/java/...`) and `WebhookTestHostsGuardTest.java`

## Interfaces

- **Consumes:**
  - From the backend: `POST /api/v1/orgs/{orgId}/tokens` (plaintext returned once), `DELETE /api/v1/tokens/{tid}` (TOK-01); bearer auth and `RATE_LIMITED` 429 with `Retry-After` at 60 requests per minute per token (TOK-02); `GET/POST /api/v1/orgs/{orgId}/invites`, `POST /api/v1/invites/{token}/accept`, `DELETE /api/v1/orgs/{orgId}/members/{userId}` (INV-01); invite email with `{EMITKIT_PUBLIC_URL}/invite/{token}` (INV-02); `GET /api/v1/orgs/{orgId}/audit` and `?format=csv` (AUD-03); notification channels and rules APIs and `POST …/{cid}/test` (NTF-03); `GET /api/v1/me/notifications`, `GET /api/v1/me/notifications/stream` (NTF-06); `GET /api/v1/orgs/{orgId}/analytics` (ANL-02); `GET /api/v1/admin/health`, `GET /api/v1/admin/dlq?queue=`, `POST /api/v1/admin/dlq/{queue}/requeue|discard` (HLT-02, HLT-03; both read RabbitMQ over AMQP, so the stack needs no management plugin; the spec uses the plugin only to seed a message); `GET /api/v1/me` `features` (FLAG-01).
  - UI from the web tickets: the token copy dialog (`CopyOnceDialog`), the invite dialog and accept page, the audit table and CSV button, the channel and rule pages, the bell, the analytics page with the data-table toggle, and the admin health page.
  - Existing helpers: `login`, `acmeOrgId`, `openSharedProject`, `signInAsViewer`, `VIEWER` and `addViewerIdentity` (identity.ts; the viewer is a SYNC member of acme with the EDITOR role and has `RUN_VIEW`), `addSpecStub` (specFixtures.ts), `startRun`, `waitForRun`, `listRuns`, `resetJournal`, `requests`, `bodyOf`, `onlyRequest` (mockJournal.ts), `queryRows`, `execSql`, `ulid`, `sqlString` (db.ts), `xsrfHeaders`.
  - Test-only config (Task 1): `emitkit.notifications.extra-webhook-hosts` (list, default empty).
- **Produces:**
  - `support/flags.ts`:
    - `setFlag(key: string, enabled: boolean): void` runs `UPDATE feature_flags SET enabled = … WHERE key = …` through `execSql` (key is a constant from the FLAG-01 enum, checked with a regex before it goes into SQL).
    - `waitForFeature(page, key, present: boolean): Promise<void>` polls `GET /api/v1/me` `features` with `expect.poll`, timeout 60 s, because the flag cache is 30 s.
  - `support/mail.ts`: `invitationTokenFor(address: string): Promise<string>` reads the GreenMail management API (on the host port the compose file publishes) for the newest message to the address, and returns the token from the `/invite/{token}` link. Never logs the body.
  - `support/slack.ts`: `slackPosts(): Promise<{body: string}[]>` reads the journal of `slack-mock` (host `127.0.0.1:8091`, admin under `/__admin`).
  - Test-only config: `emitkit.notifications.extra-webhook-hosts` lists hosts (`slack-mock:8080`) that the validator accepts in addition to `hooks.slack.com` and `discord.com`, with `http` allowed for them. Only the e2e overlay sets it, and only under the `e2e` Spring profile: with a non-empty list under any other profile the app fails at startup.
  - Stack services: `greenmail` (image `greenmail/standalone:<pinned 2.x tag>`, SMTP 3025 on `app`, management API published on `127.0.0.1:8025`), `slack-mock` (WireMock, `127.0.0.1:8091`, `app` only).

## Tasks

### Task 1: Test allowlist for webhook hosts

- [ ] **Step 1: Write the failing test**

```java
// in the existing validator test (NTF-03)
@Test void extraTestHost_acceptedOverHttp() {
  // validator configured with extraWebhookHosts = ["slack-mock:8080"]
  // "http://slack-mock:8080/services/T0/B0/e2e" -> valid
}
@Test void nonEmptyList_withoutE2eProfile_failsStartup() { /* WebhookTestHostsGuard with profiles [prod] and ["slack-mock:8080"] throws IllegalStateException naming the property, not the host */ }
@Test void nonEmptyList_withE2eProfile_ok() { }
@Test void emptyList_anyProfile_ok() { }
@Test void unlistedHost_stillRejected() {
  // "http://slack-mock:8080/..." with an empty list -> rejected (same error as today for non-slack hosts)
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*WebhookUrl*'` (use the real test class name)

- [ ] **Step 3: Implement** the list property `emitkit.notifications.extra-webhook-hosts` on the validator's configuration (empty by default; the guard above enforces the profile rule in api and worker). A listed `host:port` is accepted over `http` and `https`, and the path is not checked. Keep the existing `hooks.slack.com` and `discord.com/api/webhooks` rules as they are.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*WebhookUrl*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): test-only extra webhook hosts for the notification validator"`

### Task 2: Stack services, flags and helpers

- [ ] **Step 1: Write the failing test**

```ts
// team.spec.ts (first test; the stack must be up with every flag on)
import { expect, test } from '@playwright/test';
import { waitForFeature } from './support/flags';
import { slackPosts } from './support/slack';

test('the new services answer and the flags are on', async ({ request, page }) => {
  await waitForFeature(page, 'API_TOKENS', true);
  expect(await slackPosts()).toEqual([]);
  const mail = await request.get('http://127.0.0.1:8025/api/user');  // GreenMail management API is reachable
  expect(mail.status()).toBeLessThan(500);
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/team.spec.ts -g "services answer"`

- [ ] **Step 3: Implement**
  - `docker-compose.e2e.yml`:
    - `greenmail`: `ports: ["127.0.0.1:8025:8080"]`, `environment: GREENMAIL_OPTS: "-Dgreenmail.setup.test.smtp -Dgreenmail.setup.test.api -Dgreenmail.hostname=0.0.0.0 -Dgreenmail.auth.disabled"`, `networks: [app]`. Verify the management path against the pinned image before writing `mail.ts`, and fix the URL in the helper if it differs.
    - `slack-mock`: WireMock, mappings `./e2e/slack-mock/mappings`, `ports: ["127.0.0.1:8091:8080"]`, `networks: [app]`.
    - `api`: `EMITKIT_NOTIFICATIONS_EXTRA_WEBHOOK_HOSTS: slack-mock:8080`, `SPRING_MAIL_HOST: greenmail`, `SPRING_MAIL_PORT: "3025"`.
    - `worker`: the same `SPRING_MAIL_*` values (NTF-04 sends the mail).
  - `e2e.sh`: enable every flag after health through the function `enable_v2_flags` (`UPDATE feature_flags SET enabled = true`, then `sleep 31` because the flag cache lives 30 s). E2E-01 adds the same function; add it only if it is not already defined, and call it once.
  - `execSql` in `db.ts`, added only if absent (E2E-01 adds the same function): `docker exec -i emitkit-e2e-postgres-1 psql … -v ON_ERROR_STOP=1` with the SQL on stdin; the error never echoes the SQL.
  - `support/flags.ts`, `support/mail.ts`, `support/slack.ts` as in **Produces**.

- [ ] **Step 4: Run it — expect PASS**

  Run: `bash deploy/compose/e2e.sh up` then `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/team.spec.ts -g "services answer"`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): greenmail, slack mock and flag helpers for team and ops specs"`

### Task 3: Tokens and rate limit

- [ ] **Step 1: Write the failing test**

```ts
// team.spec.ts
test('a created token authenticates once, shows once, and is rate limited', async ({ page, request }) => {
  // login; Settings > Tokens > Create: name "e2e-ci", scopes runs:read, expiry 30 days
  // the CopyOnceDialog shows a token starting with "ek_"; capture it; close with "I've copied it"
  // reload the page: the token value is no longer shown anywhere (the list shows prefix only)
  // GET /api/v1/projects/{id}/runs with Authorization: Bearer <token> -> 200
  // send 60 more requests (61 total within the minute) -> the 61st is 429 with code RATE_LIMITED and a Retry-After header
  // DELETE the token in the UI -> the next call with it returns 401
});
test('a token for another org is 404 and a token without scope is 403', async ({ request }) => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/team.spec.ts`

- [ ] **Step 3: Implement** the two tests. The second test needs a second org; if the stack has only one (acme), skip it with a message and keep `tokenForOtherOrg_returns404` covered by TOK-02's integration test. Name the token from the copy dialog, never log it, and do not keep it in the journal (the journal redacts `secret` fields only, so compare on the prefix).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/team.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): api token create, call, rate limit and revoke"`

### Task 4: Invite, accept, audit and CSV

- [ ] **Step 1: Write the failing test**

```ts
// invites.spec.ts
test('an invite is emailed, accepted by a user outside the org, and audited', async ({ browser, page, request }) => {
  // addInviteeIdentity() (a GitHub user with no org memberships); login as admin; Members > Invite invitee@e2e.test, role Viewer
  // invitationTokenFor('invitee@e2e.test') -> token; the mail subject names the org
  // signInAsInvitee(browser) -> open /invite/<token> -> Accept -> redirected to the org; the invitee is a Viewer, MANUAL member
  // GET /api/v1/orgs/{orgId}/audit contains member.invite (actor: admin)
  // Audit page: filter action=member.invite shows one row; "Export CSV" downloads a file whose first line is a header row
  // the CSV contains "member.invite" and no raw token value
});
test('removing the invitee is audited as member.remove', async ({ page, request }) => {
  // Members > Remove the invitee; the response is {"willReturnOnSync": false} (a MANUAL member does not return on sync)
  // audit page filter action=member.remove shows one row
});
test('accepting the same invite twice returns 410', async ({ request }) => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/invites.spec.ts`

- [ ] **Step 3: Implement** the three tests. Each one removes the invitee's membership in `afterEach` through the API (`DELETE /api/v1/orgs/{orgId}/members/{userId}`), so the next run starts clean, and `sweepTempStubs` removes the identity stubs. The accept step uses the invitee's own page context. The viewer identity is not used here: it is already a SYNC member of acme, so accepting would answer 409.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/invites.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): invite, accept, audit log and csv export"`

### Task 5: Slack, email and the live bell on a failed run

- [ ] **Step 1: Write the failing test**

```ts
// notifications.spec.ts
test('a failed run sends Slack and email and the bell count moves without a reload', async ({ browser, page, request }) => {
  // requirePipeline(); Settings > Notifications: channel Slack (http://slack-mock:8080/services/T0/B0/e2e), "Send test" shows a toast
  // channel Email to the admin address; rule RUN_FAILED for all projects, both channels
  // viewer context open at the project's Runs page (viewer has RUN_VIEW); keep it open
  // addSpecStub("openapi: [unclosed") and startRun(...) -> waitForRun(..., 'FAILED'); failureCode SPEC_INVALID
  // slackPosts() has one POST whose body contains the run id and "SPEC_INVALID"
  // mailbox for the admin address has one message whose subject names the project
  // the viewer's bell (viewer has RUN_VIEW, so it gets the feed row) shows unread "1" within 30 s without reload (SSE)
  // the viewer's "Mark all read" sets the count to nothing
});
test('a channel whose endpoint fails shows last_error', async ({ page }) => {
  // channel URL pointing at slack-mock path "/services/fail" which the mock answers 500 three times;
  // the channel row shows a last error text; the send test toast says it failed
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/notifications.spec.ts`

- [ ] **Step 3: Implement** the two tests. Stub the failing endpoint with a `slack-mock` mapping file `deploy/compose/e2e/slack-mock/mappings/fail.json` (500 for `/services/fail`) in the same change. The viewer's page is opened with `signInAsViewer` from identity.ts. Keep the first test's slack body check on fields, not the whole Block Kit payload.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/notifications.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): slack and email on failed run, live bell"`

### Task 6: Analytics and admin health

- [ ] **Step 1: Write the failing test**

```ts
// analytics.spec.ts
test('the analytics page renders a chart with a data table toggle', async ({ page, request }) => {
  // login; open /orgs/{orgId}/analytics with the project filter and the last 7 days
  // requirePipeline(); startRun(page, projectId, false) (a dry run is not counted) -> waitForRun; the run is today's, which the API computes live, so no wait for the nightly rollup
  // GET /api/v1/orgs/{orgId}/analytics?projectId&from&to: the last day has runs >= 1, and the days array has one entry per day
  // a chart labelled "Runs per day" (role img) is visible; "View data table" shows a table whose rows match the API
  // date-range change updates the URL query (?from=...&to=...)
});

// health.spec.ts  (platform admin)
test('the health page lists a worker and a DLQ message can be requeued', async ({ page, request }) => {
  // requirePipeline(); make the e2e admin a platform admin: execSql UPDATE users SET is_platform_admin = true WHERE login = <sqlString(admin login)>
  // /admin/health: a worker row with a recent heartbeat (HLT-01)
  // publish one message to generation.dlq through RabbitMQ management (POST /api/exchanges/%2F/amq.default/publish, routing_key generation.dlq,
  //   payload {"runId":"<id of an existing finished run>","attempt":1}, property headers __TypeId__ = dev.emitkit.common.messaging.GenerationJob)
  //   a finished run, so the worker that consumes the requeued job returns at once instead of failing
  // the DLQ list shows it; "Requeue" + confirm -> GET /api/v1/admin/health shows generation.dlq messages 0 (poll), and the audit table
  //   has one dlq.requeue row with org_id NULL (queryRows)
});
test('a non-admin is refused the health page', async ({ browser }) => { });   // NoAccessState, and GET /api/v1/admin/health -> 403
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/analytics.spec.ts e2e/parity/v2/health.spec.ts`

- [ ] **Step 3: Implement** both specs. The e2e overlay switches the `rabbitmq` service to `rabbitmq:4.4.0-management-alpine` and publishes `127.0.0.1:15672` (guest credentials come from the stack's `RABBITMQ_USER` and `RABBITMQ_PASSWORD`). The application itself never calls it, because the production broker has no management plugin; the spec uses it only to seed the DLQ. The platform-admin flag is set by SQL and restored in `afterAll` (`UPDATE … SET is_platform_admin = false`). Check the page with the health page's own `data-testid`-free roles (table captions "Queues", "Dead-letter queue").

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/analytics.spec.ts e2e/parity/v2/health.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): analytics page and admin health with dlq requeue"`

### Task 7: Flag-off returns 404

- [ ] **Step 1: Write the failing test**

```ts
// flags.spec.ts
test.setTimeout(120_000);   // the flag cache is 30 s, so the test waits up to two cache periods
test('with API_TOKENS off, the tokens route is 404 and the nav entry is hidden', async ({ page, request }) => {
  // setFlag('API_TOKENS', false); waitForFeature(page, 'API_TOKENS', false)
  // GET /api/v1/orgs/{orgId}/tokens -> 404 with code "NOT_FOUND"
  // Settings sub-nav has no "Tokens" link; visiting /orgs/{orgId}/settings/tokens shows the not-found state
  // finally: setFlag('API_TOKENS', true); waitForFeature(page, 'API_TOKENS', true)
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/flags.spec.ts`

- [ ] **Step 3: Implement** the test. The restore step runs in `finally`, so a failing assertion still turns the flag back on for the rest of the suite.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/flags.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): flagged route is 404 with the flag off"`

---

## Done when

- [ ] All tasks above are committed on `ticket/e2e-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind each v2 flag and on when the flag is on. The flag-off test passes and restores the flag.
- [ ] PR description lists the test-only config (`emitkit.notifications.extra-webhook-hosts`, the SMTP settings in the e2e overlay) and says they are set only in the e2e overlay.
