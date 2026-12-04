# NTF-06 · In-app notification feed backend

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn outbox domain events into per-user feed rows, expose the feed over REST, and push the unread count to each signed-in user over SSE.

**Lane:** API · **Depends on:** [NTF-01](NTF-01-outbox-relay.md), [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~800 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-06`

**Spec:** v2 §7 (in-app feed), §9 (`/me/notifications*`) · **Flag:** `IN_APP_FEED` (API returns 404 when off for every org of the caller; the consumer writes no rows for an org where it is off)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create:
  - `backend/domain/src/main/resources/db/migration/V17__notifications.sql`
  - `backend/domain/src/main/java/dev/emitkit/domain/Notification.java`, `NotificationRepository.java`
  - `backend/domain/src/main/java/dev/emitkit/domain/NotificationEvent.java` **only if it is not on `main` yet** (NTF-03 creates the same file; whichever lands second keeps the existing one; the content must be identical: the seven values in the order of v2 §7)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/NotificationFeedService.java` (insert, list, mark read, purge)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/NotificationFeedTopology.java` (queue, DLQ, bindings)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/NotificationFeedConsumer.java` (`@RabbitListener` on `notifications.feed`)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/FeedContent.java` (pure: event → feed event, title, body, link, recipient rule)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/FeedAccess.java` (the flag check for `/me/notifications*`)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/NotificationFeedController.java` (`/api/v1/me/notifications*`)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/FeedStreamService.java` (SSE per user)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/FeedSubscriber.java` (Redis listener on `feed:user:{userId}`, one dispatch thread, modelled on `runs/RedisLogSubscriber`)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/NotificationRetentionJob.java` (nightly)
  - `backend/api-app/src/main/java/dev/emitkit/api/notifications/FeedMessages.java` (JSON records `NotificationItem`, `NotificationPage`, `MarkReadRequest`, `MarkReadResponse`, `FeedFrame`)
- Modify:
  - `backend/api-app/src/main/resources/application.yml`: `emitkit.feed.heartbeat: 15s`, `emitkit.feed.timeout: 30m`
  - Regenerate: `frontend/openapi.json`, `frontend/src/lib/api/generated/schema.d.ts` (via `scripts/export-openapi.sh`, not hand-edited)
- Test:
  - `backend/api-app/src/test/java/dev/emitkit/api/notifications/NTF06StoreIT.java`
  - `backend/api-app/src/test/java/dev/emitkit/api/notifications/NTF06ConsumerIT.java`
  - `backend/api-app/src/test/java/dev/emitkit/api/notifications/NTF06FeedControllerIT.java`
  - `backend/api-app/src/test/java/dev/emitkit/api/notifications/NTF06FeedStreamIT.java`

## Interfaces
- **Consumes:**
  - From [NTF-01](NTF-01-outbox-relay.md): exchange `Queues.EVENTS_EXCHANGE = "emitkit.events"` (topic, routing key = event type); the AMQP body is the envelope JSON (not the Jackson converter), decoded with `dev.emitkit.common.events.DomainEventCodec.fromJson(String)`. Records in `dev.emitkit.common.events` (first three components `id, orgId, occurredAt`):
    - `RunFinished(…, runId, projectId, repoFullName, specSourceId, status, trigger, version, durationMs, failureCode)`; `status` is the string `SUCCESS`, `FAILED` or `CANCELLED`
    - `ApprovalRequested(…, runId, projectId, repoFullName, breakingChangeCount)`
    - `PrOpened(…, runId, projectId, repoFullName, prNumber, prUrl)`
    - `ReleaseTagged(…, projectId, repoFullName, tag, commitSha, prNumber)`
    - `PublishFinished(…, publishJobId, projectId, targetId, registry, status, registryUrl, failureCode)`; `status` is `SUCCEEDED` or `FAILED`
    - `id()` is the event ULID: the dedupe key.
  - From FLAG-01: `FeatureFlags.isEnabled(FeatureFlag.IN_APP_FEED, orgId)` (`dev.emitkit.domain.FeatureFlags`, `dev.emitkit.common.flags.FeatureFlag`). `@RequiresFlag` is **not** used here: `/me/notifications` has no org in its path, so the FLAG-01 startup check rejects the annotation on it (a `global = false` route needs `{orgId}` or exactly one variable `FlagOrgResolver` knows).
  - Existing: `OrgMemberRepository.findByOrgId(String)` / `findByUserId(String)`, `OrgMember.getRole()`, `RolePermissions.of(Role)` and `Permission.RUN_VIEW` (`dev.emitkit.api.access`), `@CurrentUser EmitKitUser` (`dev.emitkit.api.auth`), `StringRedisTemplate`, `RedisConnectionFactory`, ShedLock (`api/jobs/SchedulingConfig`), test configs `PostgresTestConfig`, `RabbitTestConfig`, `RedisTestConfig`.
- **Produces:**
  - Table `notifications` (V17), v2 §7 plus `source_event_id` for redelivery dedupe:
    ```sql
    CREATE TABLE notifications (
      id              varchar(26)  PRIMARY KEY,
      user_id         varchar(26)  NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      org_id          varchar(26)  NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
      event           varchar(32)  NOT NULL CONSTRAINT notifications_event_check
                        CHECK (event IN ('RUN_FAILED','RUN_SUCCEEDED','PR_OPENED','RELEASE_TAGGED',
                                         'APPROVAL_REQUIRED','PUBLISH_FAILED','PUBLISH_SUCCEEDED')),
      source_event_id varchar(26)  NOT NULL,
      title           varchar(200) NOT NULL,
      body            varchar(1000) NOT NULL,
      link            varchar(500) NOT NULL,
      read_at         timestamptz,
      created_at      timestamptz  NOT NULL
    );
    CREATE UNIQUE INDEX notifications_event_user_uq ON notifications (source_event_id, user_id);
    CREATE INDEX notifications_user_created_idx ON notifications (user_id, created_at DESC, id DESC);
    ```
    `link` is always an app-relative path starting with `/`. `created_at` is written truncated to milliseconds, so the cursor below is exact.
  - `dev.emitkit.domain.NotificationEvent { RUN_FAILED, RUN_SUCCEEDED, PR_OPENED, RELEASE_TAGGED, APPROVAL_REQUIRED, PUBLISH_FAILED, PUBLISH_SUCCEEDED }` (shared with NTF-03), stored with `@Enumerated(EnumType.STRING)`.
  - Event mapping (`FeedContent`):

    | DomainEvent | Feed `event` | Recipients (members of `event.orgId()`) | `link` |
    |---|---|---|---|
    | `RunFinished` `SUCCESS` | `RUN_SUCCEEDED` | role holds `RUN_VIEW` | `/runs/{runId}` |
    | `RunFinished` `FAILED` | `RUN_FAILED` | role holds `RUN_VIEW` | `/runs/{runId}` |
    | `RunFinished` `CANCELLED` | none | | |
    | `PrOpened` | `PR_OPENED` | role holds `RUN_VIEW` | `/runs/{runId}` |
    | `ReleaseTagged` | `RELEASE_TAGGED` | role holds `RUN_VIEW` | `/projects/{projectId}/versions` |
    | `ApprovalRequested` | `APPROVAL_REQUIRED` | role `ADMIN` only | `/runs/{runId}` |
    | `PublishFinished` `SUCCEEDED` | `PUBLISH_SUCCEEDED` | role holds `RUN_VIEW` | `/projects/{projectId}/versions` |
    | `PublishFinished` `FAILED` | `PUBLISH_FAILED` | role holds `RUN_VIEW` | `/projects/{projectId}/versions` |
    | `InviteCreated`, `TestNotification` | none (not bound) | | |

    Title `"<label>: <repoFullName>"` (for `PublishFinished`, which has no repo name, `"<label>: <registry>"`), labels `Run succeeded`, `Run failed`, `Pull request opened`, `Release tagged`, `Approval required`, `Publish succeeded`, `Publish failed`. Body: `RunFinished` → `"v" + version` when non-null, else `trigger`; `PrOpened` → `"PR #" + prNumber`; `ReleaseTagged` → `tag`; `ApprovalRequested` → `breakingChangeCount + " breaking changes"`; `PublishFinished` → `registry + " " + status`. Title and body are cut to the column sizes.
  - RabbitMQ (declared in api-app by `NotificationFeedTopology`): durable queue `notifications.feed`, bound to `emitkit.events` with routing keys `RunFinished`, `ApprovalRequested`, `PrOpened`, `ReleaseTagged`, `PublishFinished`; dead-letter exchange `""`, routing key `notifications.feed.dlq`; durable queue `notifications.feed.dlq`.
  - Redis: channel `feed:user:{userId}`, payload `changed`. Published after the transaction commits: once per recipient by the consumer, and to the caller after a mark-read.
  - `GET /api/v1/me/notifications?cursor=&limit=` → 200
    ```json
    {"items":[{"id":"01J…","event":"RUN_FAILED","title":"Run failed: acme/petstore","body":"v1.4.0","link":"/runs/01J…","readAt":null,"createdAt":"2026-11-29T10:00:00Z"}],
     "nextCursor":"1764410400000_01J…",
     "unreadCount":3}
    ```
    `limit` default 20, max 50 (larger is clamped, below 1 → 400). Order `created_at DESC, id DESC`. `cursor` is `<epochMillis of the last item's created_at>_<id>`; a malformed cursor → 400 `VALIDATION_FAILED`. `nextCursor` is `null` on the last page. `unreadCount` counts the caller's rows with `read_at IS NULL` across all orgs. Only the caller's rows are ever returned.
  - `POST /api/v1/me/notifications/read`, body `{"ids":["01J…"]}` or `{"all":true}`. Exactly one form; neither, both, or more than 100 ids → 400 `VALIDATION_FAILED`. Sets `read_at = now()` where `user_id` = caller and `read_at IS NULL`. Ids that are not the caller's are ignored (no 404, no change). Response 200 `{"unreadCount":2}`.
  - `GET /api/v1/me/notifications/stream` (`text/event-stream`). Frames: `event: feed`, `id: <seq>`, `data: {"seq":1764410400123,"unreadCount":3,"latest":<NotificationItem or null>}`. One frame on connect, then one per `changed` message. `seq` per stream is `max(System.currentTimeMillis(), lastSeq + 1)`, so it rises across reconnects (frontend `useEventStream` drops frames whose `seq` is not above the last). `latest` is the caller's newest row across orgs. A `: heartbeat` comment every 15 s. The emitter times out after 30 min.
  - Flag check (`FeedAccess.require(userId)`): the three endpoints return 404 `NOT_FOUND` unless `FeatureFlags.isEnabled(IN_APP_FEED, null)` is true or `isEnabled(IN_APP_FEED, orgId)` is true for at least one org in `OrgMemberRepository.findByUserId(userId)`.
  - Retention: `NotificationRetentionJob` deletes rows with `created_at < now() - interval '30 days'`, `@Scheduled(cron = "0 15 3 * * *", zone = "UTC")` + `@SchedulerLock(name = "notificationRetention", lockAtMostFor = "PT30M")` (as `RetentionJob`).
  - OpenAPI schema names: `NotificationItem`, `NotificationPage`, `MarkReadRequest`, `MarkReadResponse`, `FeedFrame` (the stream documented with `@ApiResponse` text, like `RunLogsController`).

## Tasks

### Task 1: Schema, entity and feed store

- [ ] **Step 1: Write the failing test**

```java
// NTF06StoreIT (@SpringBootTest + PostgresTestConfig)
@Test void insertIfAbsent_sameEventAndUserTwice_secondReturnsFalse_oneRow() { }
@Test void insertIfAbsent_insideTransaction_duplicateDoesNotAbortTransaction() { }
// insert row A, duplicate of A, then row B in one TransactionTemplate: commit succeeds, 2 rows exist
@Test void list_45RowsSomeSharingCreatedAt_pagesOf20_noRepeatsNoGaps() { }
// 45 rows, 10 of them with the same created_at: pages of 20, 20, 5; union == all 45 ids; last nextCursor null
@Test void markRead_ids_onlyCallersRows_othersUnchanged() { }
@Test void markRead_all_setsReadAtOnUnreadRows() { }
@Test void unreadCount_countsAcrossOrgs() { }
@Test void purge_deletesRowsOlderThan30Days_keepsNewer() { }  // rows at now-31d and now-29d: only the second remains
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :api-app:test --tests 'NTF06StoreIT'`

- [ ] **Step 3: Implement**
  - `V17__notifications.sql` as in **Produces**. `NotificationEvent` only if absent (see **Files**).
  - `Notification` extends `BaseEntity`, `@Table(name = "notifications")`; `event` is `@Enumerated(EnumType.STRING) NotificationEvent`; timestamps are `Instant`.
  - `NotificationRepository`:
    - `@Modifying @Query(nativeQuery = true, value = "INSERT INTO notifications (id, user_id, org_id, event, source_event_id, title, body, link, created_at) VALUES (…) ON CONFLICT (source_event_id, user_id) DO NOTHING") int insertIfAbsent(...)`. Use `ON CONFLICT`, not catch-the-exception: in Postgres a failed insert aborts the whole transaction.
    - keyset page: `WHERE n.userId = :userId AND (n.createdAt < :ts OR (n.createdAt = :ts AND n.id < :id)) ORDER BY n.createdAt DESC, n.id DESC`, plus the first-page variant; fetch `limit + 1` to know if a next page exists.
    - `countByUserIdAndReadAtIsNull`, `findFirstByUserIdOrderByCreatedAtDescIdDesc`, bulk `@Modifying` mark-read by ids and for all (both filtered by `userId` and `readAt IS NULL`), `@Modifying deleteByCreatedAtBefore(Instant)`.
  - `NotificationFeedService`: `insertIfAbsent(...)` returns `true` when one row was written; `page(userId, cursor, limit)`; `markRead(userId, ids | all)` returns the new unread count; `purgeOlderThan(Instant)`. Created-at is `Instant.now().truncatedTo(ChronoUnit.MILLIS)` (there is no `Clock` bean in api-app unless SCH-01 has merged; do not depend on one).

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'NTF06StoreIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): notifications feed table and store"`

### Task 2: Consumer for domain events

- [ ] **Step 1: Write the failing test**

```java
// NTF06ConsumerIT (@SpringBootTest + Postgres, Rabbit, Redis test configs). Events are built as records, encoded with
// DomainEventCodec.toJson and sent as raw Messages to emitkit.events with routing key = type.
// Org has one ADMIN, one EDITOR, one VIEWER; IN_APP_FEED allowlisted for the org unless noted.
@Test void runFinishedSuccess_createsOneRowPerMemberWithRunView() { }       // 3 rows, event RUN_SUCCEEDED, link "/runs/{runId}"
@Test void runFinishedCancelled_createsNoRows() { }
@Test void approvalRequested_adminsOnly() {
  // exactly one row, for the ADMIN, event APPROVAL_REQUIRED, link starts with "/runs/"
}
@Test void redeliveredEvent_noSecondRow() { }                                // same envelope sent twice: still 3 rows
@Test void publishFinishedFailed_mapsToPublishFailed_linkToVersions() { }
@Test void otherOrgsMembers_getNoRows() { }
@Test void flagOffForOrg_writesNothing() { }
@Test void malformedEnvelope_deadLettered_noRows() { }                       // body "not json" ends up in notifications.feed.dlq
@Test void afterCommit_publishesChangedToEachRecipientChannel() { }          // subscribe feed:user:{id} for the 3 users; each gets "changed"
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'NTF06ConsumerIT'`

- [ ] **Step 3: Implement**
  - `NotificationFeedTopology` (`@Configuration(proxyBeanMethods = false)`): a `Declarables` bean with `new TopicExchange(Queues.EVENTS_EXCHANGE)` (same settings as NTF-01), the two queues and the five bindings in **Produces**.
  - `NotificationFeedConsumer`: `@RabbitListener(queues = "notifications.feed", concurrency = "1", ackMode = "AUTO")` (explicit, so it holds even if a global listener setting is added later), method `void onEvent(org.springframework.amqp.core.Message message)`.
    1. `DomainEventCodec.fromJson(new String(message.getBody(), UTF_8))`. An `IllegalArgumentException` → log ERROR with `messageId` only and throw `AmqpRejectAndDontRequeueException` (→ DLQ). api-app has no listener ack settings, so any other exception also must be wrapped in `AmqpRejectAndDontRequeueException`, never left to the default requeue loop.
    2. `FeatureFlags.isEnabled(FeatureFlag.IN_APP_FEED, event.orgId())` false → return.
    3. `FeedContent` maps the event; no mapping → return.
    4. Recipients: `OrgMemberRepository.findByOrgId(event.orgId())` filtered by `RolePermissions.of(role).contains(Permission.RUN_VIEW)`, or `role == Role.ADMIN` for `APPROVAL_REQUIRED`.
    5. In one `TransactionTemplate` transaction, `insertIfAbsent` per recipient; collect user ids whose insert returned `true`.
    6. After commit, `StringRedisTemplate.convertAndSend("feed:user:" + userId, "changed")` for those users. A Redis failure is logged at WARN and does not fail the message.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'NTF06ConsumerIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): feed consumer maps domain events to notifications"`

### Task 3: REST endpoints, retention and OpenAPI

- [ ] **Step 1: Write the failing test**

```java
// NTF06FeedControllerIT (MockMvc, signed-in user; IN_APP_FEED allowlisted for the user's org unless noted)
@Test void list_returnsItemsNewestFirstWithUnreadCount() { }
@Test void list_cursorPagesWithoutRepeats() { }
@Test void list_malformedCursor_returns400() { }                // cursor "abc" → 400, code VALIDATION_FAILED
@Test void list_limit80_clampedTo50() { }
@Test void markRead_byIds_setsReadAt_returnsUnreadCount() { }
@Test void markRead_all_returnsZeroUnread() { }
@Test void markRead_neitherIdsNorAll_returns400() { }           // 400, code VALIDATION_FAILED
@Test void markRead_bothIdsAndAll_returns400() { }
@Test void markRead_publishesChangedToCallerChannel() { }
@Test void otherUsersRows_notListed_andNotMarkedRead() { }
@Test void flagOffForAllCallerOrgs_returns404() { }             // all three endpoints, code NOT_FOUND
@Test void flagOnForOneOfTwoCallerOrgs_returns200() { }
@Test void retentionJob_deletesRowsOlderThan30Days() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'NTF06FeedControllerIT'`

- [ ] **Step 3: Implement**
  - `FeedAccess.require(String userId)` as in **Produces**; throws `AppException(ErrorCode.NOT_FOUND)`.
  - `NotificationFeedController`: `@RestController @RequestMapping("/api/v1/me/notifications")`; each method takes `@CurrentUser EmitKitUser` and calls `FeedAccess.require` first. `GET ""` (`cursor`, `limit` as `@RequestParam(required = false)`), `POST "/read"`. After a successful mark-read, publish `changed` on the caller's channel.
  - `FeedMessages`: the records in **Produces**.
  - `NotificationRetentionJob`: as in **Produces**, calling `purgeOlderThan(Instant.now().minus(30, ChronoUnit.DAYS))`.
  - Run `scripts/export-openapi.sh` and commit `frontend/openapi.json` and the regenerated `schema.d.ts` with this task.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'NTF06FeedControllerIT' --tests 'OpenApiSnapshotTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): notifications feed endpoints, retention and openapi"`

### Task 4: SSE stream

- [ ] **Step 1: Write the failing test**

```java
// NTF06FeedStreamIT (@SpringBootTest(webEnvironment = RANDOM_PORT) + Redis; reads the stream with java.net.http)
@Test void connect_sendsCurrentStateAsFeedFrame() { }          // first frame: event "feed", unreadCount 2, latest.id = newest row
@Test void changedMessage_sendsNewStateFrame() {
  // insert one row, PUBLISH feed:user:{userId} changed → next frame unreadCount 3, latest.id == new row id
}
@Test void seq_strictlyIncreasesAcrossFrames() { }
@Test void noRows_latestIsNull_unreadZero() { }
@Test void otherUsersChannel_sendsNoFrame() { }
@Test void heartbeat_sentWhenIdle() { }                        // emitkit.feed.heartbeat=200ms in the test: a ": heartbeat" line arrives
@Test void flagOff_returns404() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'NTF06FeedStreamIT'`

- [ ] **Step 3: Implement**
  - `FeedSubscriber`: own `RedisMessageListenerContainer` with one dispatch thread, as `runs/RedisLogSubscriber`. `Runnable subscribe(String userId, Runnable onChange)` adds a listener on `ChannelTopic("feed:user:" + userId)` and returns the remover.
  - `FeedStreamService.stream(userId)`: `new SseEmitter(timeout.toMillis())`. Subscribe, then send the first frame. On each `changed`, recompute `{unreadCount, latest}` and send a frame with the next `seq`. One serial executor per stream (as `LogStreamService.Stream`), so frames never interleave. A scheduled heartbeat sends `SseEmitter.event().comment("heartbeat")`. On completion, timeout, error or failed write: cancel the heartbeat and remove the subscription.
  - Controller: `@GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)` returns the `SseEmitter`, after `FeedAccess.require`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'NTF06FeedStreamIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): notifications sse stream"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-06`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `IN_APP_FEED`: the endpoints return 404 and the consumer writes no rows while it is off; both work when it is on.
- [ ] `redeliveredEvent_noSecondRow` passes (README review focus 4: no duplicate feed rows).
- [ ] PR description lists what this ticket **Produces** (endpoints, frame shape, `NotificationEvent`) so NTF-08 can start.
