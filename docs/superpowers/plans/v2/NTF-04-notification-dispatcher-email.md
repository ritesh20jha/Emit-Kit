# NTF-04 · notification-dispatcher + email sender

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a worker consumer that turns domain events into per-channel deliveries, matches the rules and mutes, sends email through Spring Mail, retries transient failures 3 times with backoff, and records the last error on the channel.

**Lane:** WRK · **Depends on:** [NTF-03](NTF-03-notification-channels-api.md) · **Size budget:** ~850 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-04`

**Spec:** v2 §7 (dispatcher, senders, retries)

**Flag:** `NOTIFICATIONS` (checked in the dispatcher and again in the delivery step; nothing is sent or queued while it is off)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `backend/common/src/main/java/dev/emitkit/common/messaging/Queues.java` (queue names)
- Create: `backend/common/src/main/java/dev/emitkit/common/messaging/NotificationDeliveryJob.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/messaging/RabbitTopologyConfig.java` (declare the dispatch, deliver and retry queues)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/notify/NotificationDispatcher.java` (listens on `notifications.dispatch`, decides channels)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/notify/NotificationDeliverer.java` (listens on `notifications.deliver`, claims, sends, retries, records errors)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/notify/NotificationSender.java` (SPI), `DirectNotificationHandler.java` (SPI for events that bypass rules, used by INV-02), `EmailSender.java`, `NotificationContent.java` (title, body, link per event), `NotificationMessage.java` (record), `RuleMatcher.java` (event to `NotificationEvent`, rules, mutes), `TransientSendException.java`, `PermanentSendException.java`
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/NotificationRuleRepository.java` (matching-channel query) and `NotificationMuteRepository.java` (muted-email query), both created by NTF-03
- Modify (only if FLAG-01 did not already register it in the worker): `backend/worker-app/src/main/java/dev/emitkit/worker/config/WorkerPersistenceConfig.java` (`@Import(FeatureFlags.class)`; the worker does not scan `dev.emitkit.domain`)
- Create: `backend/worker-app/src/main/resources/templates/notifications/event-email.html`
- Modify: `backend/worker-app/src/main/resources/application.yml` (`spring.mail.*`, `emitkit.worker.notifications.mail-from`; the SPA base URL is the existing `emitkit.web.base-url`)
- Modify: `deploy/compose/docker-compose.prod.yml` (worker `environment`: `EMITKIT_WEB_BASE_URL: https://${EMITKIT_SITE_ADDRESS}` as on the api service, which the worker lacks today, plus `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`, `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`, `EMITKIT_MAIL_FROM` read from `.env.prod` with empty or sensible defaults) and `deploy/compose/.env.prod.example` (document the five mail variables). With no SMTP host set, sends fail as transient errors and show up as the channel's last error
- Modify: `backend/gradle/libs.versions.toml` (add `spring-boot-starter-mail` and `spring-boot-starter-thymeleaf` with no version, as the other Boot starters in the catalog, and `greenmail-junit5 = com.icegreen:greenmail-junit5` pinned to an exact 2.1.x release at least two weeks old)
- Modify: `backend/worker-app/build.gradle.kts` (add the two starters and `testImplementation(libs.greenmail.junit5)`)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/notify/NTF04DispatcherIT.java` (`@SpringBootTest` with the properties and `@ActiveProfiles("test")` of `messaging/RabbitTopologyIT`, Testcontainers Postgres and RabbitMQ the same way, plus a `redis:8.10.3-alpine` `GenericContainer` with `@ServiceConnection(name = "redis")` for the claim, GreenMail, a fake `NotificationSender` bean for retry tests)

## Interfaces

- **Consumes:**
  - From NTF-01: `DomainEventCodec.fromJson`, the event records, `DomainEvent.projectId()` (null for `InviteCreated` and `TestNotification`), `Queues.EVENTS_EXCHANGE`, and the envelope. The AMQP body is the raw envelope JSON, not the Jackson converter's output.
  - From NTF-03: tables `notification_channels`, `notification_rules`, `notification_mutes`; the channel column `target_enc` (encrypted with `SecretContext("notification_channels", "target_enc", channelId)`); `last_error` and `last_error_at`; `NotificationEvent`; `NotificationMuteRepository`.
  - From FLAG-01: `FeatureFlags.isEnabled(FeatureFlag.NOTIFICATIONS, orgId)`.
  - From v1: `SecretCipher`, `StringRedisTemplate` (worker already uses Redis), `users.email`.
- **Produces:**

**Queues** (`Queues`, in `common`):

```java
public static final String NOTIFICATIONS_DISPATCH_QUEUE = "notifications.dispatch"; // bound to emitkit.events, key "#"
public static final String NOTIFICATIONS_DELIVER_QUEUE  = "notifications.deliver";  // NotificationDeliveryJob messages
public static final List<String> NOTIFICATIONS_RETRY_QUEUES =
    List.of("notifications.retry.2s", "notifications.retry.10s", "notifications.retry.60s");
// TTLs 2 000 / 10 000 / 60 000 ms; dead-letter exchange "" (default), routing key "notifications.deliver"
```

**Message** (`common.messaging.NotificationDeliveryJob`, JSON via the worker's trusted converter):

```java
public record NotificationDeliveryJob(String eventJson, @Nullable String channelId, int failedAttempts) {}
// failedAttempts = number of failed sends so far; 0 for the first send.
// channelId == null marks a direct job: the event goes to its DirectNotificationHandler, not to a channel.
```

**Direct handlers** (SPI, `dev.emitkit.worker.notify`). Some events are sent to a fixed recipient and never through rules or channels. INV-02's invite email is the first:

```java
public interface DirectNotificationHandler {
  /** True when this handler owns the event. At most one handler may support a given event. */
  boolean supports(DomainEvent event);
  /** Sends it. Checks its own feature flag. Throws TransientSendException (or any RuntimeException) to retry,
   *  PermanentSendException to stop. Must never put a secret, link or address in an exception message. */
  void send(DomainEvent event);
}
```

**Event to rule mapping** (`RuleMatcher`, fixed):

| Domain event | Condition | `NotificationEvent` |
|---|---|---|
| `RunFinished` | `status == SUCCESS` | `RUN_SUCCEEDED` |
| `RunFinished` | `status == FAILED` | `RUN_FAILED` |
| `RunFinished` | `status == CANCELLED` | none (no notification) |
| `ApprovalRequested` | | `APPROVAL_REQUIRED` |
| `PrOpened` | | `PR_OPENED` |
| `ReleaseTagged` | | `RELEASE_TAGGED` |
| `PublishFinished` | `status == SUCCEEDED` / `FAILED` | `PUBLISH_SUCCEEDED` / `PUBLISH_FAILED` |
| `InviteCreated` | | none. Goes to its `DirectNotificationHandler` (INV-02) before rule matching. |
| `TestNotification` | | none. Sent only to `channelId`, ignoring rules. |

**Dispatcher flow** (`notifications.dispatch`):
1. Decode the envelope with `DomainEventCodec.fromJson`. A malformed envelope is logged at ERROR with the message id and acked. It is not requeued.
2. Direct events: if any injected `DirectNotificationHandler` (an empty list is fine) `supports(event)`, publish `NotificationDeliveryJob(eventJson, null, 0)` and stop. This runs before the `NOTIFICATIONS` check, because direct handlers have their own flag (`INVITES` for INV-02).
3. If `NOTIFICATIONS` is off for `event.orgId()`, ack and stop.
4. `TestNotification`: publish one job for `channelId` and stop.
5. Map to a `NotificationEvent` (table above). No mapping: ack and stop.
6. Matching rules: rows where `org_id = event.orgId()` and `event` matches and (`project_id IS NULL` or `project_id = event.projectId()`). Keep only enabled channels. For each distinct channel, publish `NotificationDeliveryJob(eventJson, channelId, 0)` to `notifications.deliver`.

**Listener settings.** The worker's `application.yml` sets `spring.rabbitmq.listener.simple.acknowledge-mode: manual`, `prefetch: 1` and `concurrency: 4` for every listener. Both new listeners override that on the annotation: `@RabbitListener(queues = ..., ackMode = "AUTO", concurrency = "2")`. With `AUTO`, returning normally acks, and a listener that catches every exception therefore acks always, so nothing falls into the broker's requeue loop. Neither listener takes a `Channel` or a delivery tag. The dispatcher catches any `RuntimeException` (database or Redis down), logs ERROR with the event id and type, and acks: that event is dropped, which matches the at-most-once rule below.

**Delivery guarantee.** Per (event, channel) the send is at most once: the claim is taken before the send, so a worker that dies between the claim and the send loses that notification, and a redelivered job is never sent twice. This is the chosen trade; the pinned test is `redeliveredEvent_sentOnce`.

**Deliverer flow** (`notifications.deliver`). The listener catches every exception itself and always acks, so nothing falls into the broker's requeue loop.

Direct jobs (`channelId == null`):
- Claim as in step 1 below, with the key `emitkit:notif:claim:{eventId}:direct`.
- Find the handler that `supports(event)`; none → WARN with event id and type, ack.
- Call `send(event)`. On `PermanentSendException`, or when `failedAttempts + 1 > 3`, log WARN with the event id, type and exception class only, and ack. On any other exception, publish to the retry queue exactly as in step 7. There is no channel, so no `last_error` is written.

Channel jobs:
1. If `failedAttempts == 0`, claim with `StringRedisTemplate.opsForValue().setIfAbsent("emitkit:notif:claim:{eventId}:{channelId}", "1", Duration.ofDays(1))`. If the claim already exists, ack and stop. This makes a redelivered event send once. Jobs with `failedAttempts > 0` skip the claim, because the retry chain owns them.
2. Load the channel. If it is missing or disabled now, ack and stop.
3. Feature check (`NOTIFICATIONS` for the event's org). If off, ack and stop.
4. Decrypt `target_enc`. Pick the sender for `kind`. If none is registered for that kind, log WARN with the channel id and ack. (NTF-05 adds Slack and Discord.)
5. For `EMAIL`, drop recipients that are users who muted this project (`users.email` matches, case-insensitive, and `notification_mutes` has `(user_id, project_id)`). Use `NotificationMuteRepository.findMutedEmails(event.projectId(), lowercasedRecipients)`, a JPQL `@Query` that joins `NotificationMute` to `User` on the user id and returns `lower(u.email)` where `m.id.projectId = :projectId and lower(u.email) in :emails`. When `event.projectId()` is null (`TestNotification`), skip this step. If no recipient remains, ack and stop.
6. Send. Success: if `last_error` is set, clear `last_error` and `last_error_at`. Ack.
7. Failure:
   - `PermanentSendException`, or `failedAttempts + 1 > 3`: record the channel error (`recordError`) and ack. The error text is the exception's simple class name plus its message, with any `https?://\S+` replaced by `[redacted]`, and truncated to 1000 characters.
   - Otherwise, `failedAttempts + 1` is the new count. Publish the job to `NOTIFICATIONS_RETRY_QUEUES.get(failedAttempts)` (so the 0-based index is 2 s, then 10 s, then 60 s), with `failedAttempts + 1`. Ack.
- Each job makes at most 4 send attempts in total: 1 initial, then retries after 2 s, 10 s and 60 s.

**Senders.** `NotificationSender` (SPI):

```java
public interface NotificationSender {
  NotificationChannelKind kind();
  /** @throws TransientSendException for a retryable failure, PermanentSendException otherwise */
  void send(NotificationMessage message, String target, List<String> recipients);
}
```

`recipients` is the already-filtered list for EMAIL. Other kinds receive an empty list.

Exceptions (both unchecked, extending `RuntimeException`): `TransientSendException(String message)`, `TransientSendException(String message, Throwable cause)`, and the same two constructors on `PermanentSendException`.

`EmailSender` (`@Component`, `kind = EMAIL`) has one public method beyond the SPI, which INV-02 calls:

```java
/** One HTML message to all of `to`. Classifies failures as below. */
public void sendHtml(List<String> to, String subject, String html);
```

`send(message, target, recipients)` renders `notifications/event-email` with `TemplateEngine` (variables `title`, `body`, `link`) and calls `sendHtml(recipients, message.title(), html)`. The subject is `message.title()` with every CR and LF replaced by a space (a repository name or version string must not be able to inject a header). It sends with `JavaMailSender`, one message to all recipients. From address: `emitkit.worker.notifications.mail-from`, default `EmitKit <no-reply@emitkit.local>`. Failure classification:
- `PermanentSendException`: `MailAuthenticationException`, `MailParseException`, or a `MailSendException` where any failed-address status is 5xx.
- `TransientSendException`: everything else, including connection errors and 4xx.

`NotificationMessage` (record): `String title, String body, String link, String orgId, String projectId`.

`NotificationContent` builds title, body and link from the event. Links point at the web app, so the base is `emitkit.web.base-url` (env `EMITKIT_WEB_BASE_URL`), the key `CommitOutputStep` already reads in the worker. Do not use `emitkit.public-url`: that is the API's webhook address (a tunnel URL in local dev), not the SPA's.
- Run events (`RunFinished`, `ApprovalRequested`): link `{webBaseUrl}/runs/{runId}`.
- `PrOpened`: link is `prUrl`.
- `ReleaseTagged`, `PublishFinished`: link `{webBaseUrl}/projects/{projectId}/versions`.
- Title examples: `Run succeeded: acme/petstore-sdk`, `Approval required: acme/petstore-sdk`.

**Security.** The target (email list or webhook URL) never appears in a log line, in `last_error`, or in an exception message. Check this in the tests.

## Tasks

### Task 1: Queues, message type and topology (common, worker)

- [ ] **Step 1: Write the failing test**

```java
// backend/worker-app/src/test/java/dev/emitkit/worker/notify/NTF04DispatcherIT.java
@Test void topology_declaresDispatchBoundToEventsWithHash() { }
// queue notifications.dispatch exists and has a binding from emitkit.events with routing key "#".
@Test void topology_retryQueuesHaveTtlAndDefaultDeadLetter() { }
// notifications.retry.2s TTL 2000, .10s TTL 10000, .60s TTL 60000; x-dead-letter-routing-key notifications.deliver.
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :worker-app:test --tests '*NTF04DispatcherIT'`

- [ ] **Step 3: Implement**

  - `Queues`: add the constants in **Produces**. `NotificationDeliveryJob` in `common.messaging`.
  - Worker `RabbitTopologyConfig`: declare the dispatch queue and its binding to `new TopicExchange(Queues.EVENTS_EXCHANGE)` with key `#`. Declare the deliver queue. Declare the three retry queues with `QueueBuilder.durable(name).ttl(ms).deadLetterExchange("").deadLetterRoutingKey(Queues.NOTIFICATIONS_DELIVER_QUEUE)`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*NTF04DispatcherIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): notification dispatch, deliver and retry topology"`

### Task 2: Dispatcher and rule matching

- [ ] **Step 1: Write the failing test**

```java
@Test void emailRule_projectMatch_publishesOneDeliveryPerChannel() { }
@Test void ruleWithOtherProject_noDelivery() { }
@Test void allProjectsRule_matchesAnyProject() { }
@Test void noMatchingRule_noDelivery() { }
@Test void cancelledRun_noRuleEvent_noDelivery() { }
@Test void disabledChannel_noDelivery() { }
@Test void inviteCreated_noRuleMatching_noChannelDelivery() { }
@Test void directEvent_publishesOneDirectJob_evenWhenNotificationsOff() { }
// a @TestConfiguration DirectNotificationHandler bean supports InviteCreated;
// NOTIFICATIONS off; one NotificationDeliveryJob with channelId == null is published.
@Test void testNotification_deliversOnlyToNamedChannel_ignoringRules() { }
@Test void malformedEnvelope_ackedAndLoggedAtError() { }
@Test void flagOff_noDelivery() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests '*NTF04DispatcherIT'`

- [ ] **Step 3: Implement**

  - `RuleMatcher`: the mapping table (an exhaustive `switch` over the sealed `DomainEvent`), plus a query for matching enabled channel ids. Add a repository query on `NotificationRuleRepository` (from NTF-03) that joins to `notification_channels` and filters `enabled = true`. Use `@Query` with the org, event and project-or-null parameters.
  - `NotificationDispatcher`: `@Component`, `@RabbitListener(queues = Queues.NOTIFICATIONS_DISPATCH_QUEUE)`, with the signature `void onEvent(Message message)`. Decode `message.getBody()` (UTF-8). Follow the dispatcher flow in **Produces**. Publish with `RabbitTemplate.convertAndSend("", Queues.NOTIFICATIONS_DELIVER_QUEUE, job)`.
  - Inject `List<DirectNotificationHandler>` (empty until INV-02) and apply step 2 of the flow before the flag check.
  - Use `FeatureFlags.isEnabled(NOTIFICATIONS, orgId)`. `FeatureFlags` lives in `domain`, which the worker does not scan; if it is not a worker bean yet, add `@Import(FeatureFlags.class)` to `WorkerPersistenceConfig`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*NTF04DispatcherIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): notification dispatcher matches rules per channel"`

### Task 3: Deliverer, email sender, retries, mutes and last error

- [ ] **Step 1: Write the failing test**

```java
// GreenMail for SMTP. A @TestConfiguration fake NotificationSender with kind SLACK may be used
// to script results. Use EMAIL for the real EmailSender assertions.
@Test void emailChannel_sendsOneMessageToEachRecipient() { }
@Test void mutedUserRecipient_notSent_otherRecipientsStillSent() { }
@Test void mutedProject_onlyForThatUser() { }
@Test void redeliveredEvent_sentOnce() { }
// Publish the same envelope to notifications.dispatch twice. GreenMail receives 1 message per recipient.
@Test void transientFailure_retriedOnRetryQueue_thenSucceeds_clearsLastError() { }
// Fake sender throws TransientSendException once. Two sends total. last_error is null afterwards.
@Test void allRetriesFail_fourAttemptsTotal_thenLastErrorSet() { }
// 4 send calls. last_error_at set. last_error contains no "https://" text.
@Test void permanentFailure_singleAttempt_lastErrorSet() { }
@Test void lastError_neverContainsTarget() { }
@Test void disabledMidFlight_noSend() { }
@Test void noSenderForKind_warnAndAck() { }
@Test void emailTemplate_rendersTitleBodyAndLink() { }
// The GreenMail body contains the title, the body text and the link href from NotificationContent.
@Test void smtpAuthFailure_permanent_noRetry() { }
@Test void subjectWithLineBreak_isSanitised() { }   // title containing "\r\nBcc: x@evil.test" arrives as one header line, no Bcc
@Test void claimHeldByAnotherDelivery_noSend() { }
@Test void directJob_callsHandlerOnce_redeliveryClaimed() { }
@Test void directJob_transientFailure_retriedThenSucceeds() { }
@Test void directJob_allRetriesFail_fourAttempts_warnNoChannelWrite() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests '*NTF04DispatcherIT'`

- [ ] **Step 3: Implement**

  - `NotificationDeliverer` (`@Component`, `@RabbitListener(queues = Queues.NOTIFICATIONS_DELIVER_QUEUE)`), following the deliverer flow in **Produces**, for both channel and direct jobs. Retry messages come back to the same listener through the dead-letter route, so only one listener is needed.
  - Use `StringRedisTemplate` for the claim. Use `SecretCipher.decrypt(target_enc, new SecretContext("notification_channels", "target_enc", channelId))`.
  - Group senders into a `Map<NotificationChannelKind, NotificationSender>` from the injected list.
  - `EmailSender`: add `JavaMailSender` and `TemplateEngine`. Classify exceptions as listed in **Produces**.
  - `NotificationContent`: a pure class, one method `NotificationMessage of(DomainEvent event, String webBaseUrl)`.
  - Template `notifications/event-email.html`: one page with `th:text="${title}"`, `th:text="${body}"` and `<a th:href="${link}">`. No inline script.
  - Configuration in `application.yml`:

    ```yaml
    spring:
      mail:
        host: ${SPRING_MAIL_HOST:localhost}
        port: ${SPRING_MAIL_PORT:25}
        username: ${SPRING_MAIL_USERNAME:}
        password: ${SPRING_MAIL_PASSWORD:}
    emitkit:
      worker:
        notifications:
          mail-from: ${EMITKIT_MAIL_FROM:EmitKit <no-reply@emitkit.local>}
    ```
    Merge these under the existing `spring:` and `emitkit.worker:` blocks. `emitkit.web.base-url` already exists. Inject it with `@Value("${emitkit.web.base-url}")`.
  - Add the catalog entries and build lines from **Files**.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests '*NTF04DispatcherIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): email delivery with retries, mutes and last error"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-04`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] `redeliveredEvent_sentOnce` passes (README review focus 4).
- [ ] With `NOTIFICATIONS` off, nothing is sent and nothing is queued.
- [ ] PR description lists what this ticket **Produces** (queue names, `NotificationDeliveryJob`, the `NotificationSender` and `DirectNotificationHandler` SPIs, `EmailSender.sendHtml`, the exception constructors, the rule mapping) so NTF-05 and INV-02 can start.
