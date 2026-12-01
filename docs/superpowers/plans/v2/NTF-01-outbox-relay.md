# NTF-01 · Outbox + relay to emitkit.events

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Write domain events into an outbox table inside the caller's transaction, and relay them from api-app to the RabbitMQ topic exchange `emitkit.events` with publisher confirms.

**Lane:** CORE · **Depends on:** — · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-01`

**Spec:** v2 §7 (outbox; domain events), §9

**Flag:** none. The outbox is plumbing. Nothing is sent to a user until NTF-04 or NTF-06 consume it, and those check their own flags.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/common/src/main/java/dev/emitkit/common/events/DomainEvent.java` (sealed interface), `RunFinished.java`, `ApprovalRequested.java`, `PrOpened.java`, `ReleaseTagged.java`, `PublishFinished.java`, `InviteCreated.java`, `TestNotification.java`, `DomainEventCodec.java`
- Create: `backend/common/src/main/java/dev/emitkit/common/events/package-info.java`
- Modify: `backend/common/build.gradle.kts` (`api(libs.jspecify)`: `common` has no jspecify dependency today, and `DomainEvent.projectId()` and NTF-04's `NotificationDeliveryJob` use `org.jspecify.annotations.Nullable`, the annotation the rest of the backend uses; the catalog entry `jspecify` exists)
- Modify: `backend/common/src/main/java/dev/emitkit/common/messaging/Queues.java` (add `EVENTS_EXCHANGE`)
- Create: `backend/domain/src/main/resources/db/migration/V14__outbox.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/OutboxEvent.java`, `OutboxEventRepository.java`, `DomainEventPublisher.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/events/OutboxRelay.java`, `EventsRabbitConfig.java`
- Modify: `backend/api-app/src/main/resources/application.yml` (`spring.rabbitmq.publisher-confirm-type: simple`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/messaging/RabbitTopologyConfig.java` (declare the same exchange)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/config/WorkerPersistenceConfig.java` (`@Import(DomainEventPublisher.class)`, see **Bean registration**)
- Test: `backend/common/src/test/java/dev/emitkit/common/events/DomainEventCodecTest.java`, `backend/domain/src/test/java/dev/emitkit/domain/DomainEventPublisherIT.java` (extends `PostgresIT`), `backend/api-app/src/test/java/dev/emitkit/api/events/OutboxRelayIT.java` (`@SpringBootTest`, `@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})`, as the v1 ITs do)
- Modify (test): `backend/worker-app/src/test/java/dev/emitkit/worker/messaging/RabbitTopologyIT.java` (one assertion for the exchange)

## Interfaces

- **Consumes:** `dev.emitkit.common.id.Ids.newUlid()`; `BaseEntity` (domain, DB-01); the v1 `Queues` class; the v1 `JacksonJsonMessageConverter` setup, which this ticket does **not** use for events (see envelope below).
- **Produces:**

**Exchange.** `Queues.EVENTS_EXCHANGE = "emitkit.events"`, a durable **topic** exchange. Both api-app and worker-app declare it with identical settings. Routing key = the event `type` (for example `RunFinished`). Consumers bind their own durable queues to it (NTF-04 `notifications.dispatch`, NTF-06 `notifications.feed`, and others).

**Envelope.** Every event is one UTF-8 JSON object with exactly these top-level keys. `DomainEventCodec.toJson` writes them in this order, but the stored and sent copy comes from a `jsonb` column, which reorders keys and drops whitespace. Consumers must parse by key and never compare envelopes as strings:

```json
{"id":"01J…26","type":"RunFinished","orgId":"01J…26","occurredAt":"2026-11-29T10:15:30.123Z","data":{ … }}
```

- `id`: ULID, the event id. Consumers dedupe on it. It is also the outbox row id and the AMQP `messageId`.
- `type`: one of the seven names below, equal to the routing key.
- `occurredAt`: `Instant.toString()` (UTC, ends in `Z`).
- `data`: the fields in the table below. Every listed field is always present. Nullable fields are written as JSON `null`, never omitted.
- No secret values ever appear in `data` (review focus 3).

**AMQP message for each event.** Built as a raw `org.springframework.amqp.core.Message` (bypasses the Jackson converter):
- body: the envelope bytes, UTF-8
- `contentType` `application/json`, `messageId` = event `id`, `type` = event `type`, delivery mode `PERSISTENT`
- routing key = event `type`, exchange = `emitkit.events`

**Event types.** Java records in `dev.emitkit.common.events`. The sealed interface is `DomainEvent`:

```java
public sealed interface DomainEvent permits RunFinished, ApprovalRequested, PrOpened,
    ReleaseTagged, PublishFinished, InviteCreated, TestNotification {
  String id();
  String orgId();
  Instant occurredAt();
  /** The project the event is about. Records with a projectId component override this; InviteCreated and TestNotification return null. */
  default @Nullable String projectId() { return null; }
  default String type() { return getClass().getSimpleName(); }
}
```

Each record's first three components are `String id, String orgId, Instant occurredAt`. The rest, in order, are the `data` fields. Every enum-like field (`status`, `trigger`, `registry`, `role`) is a `String` holding the enum name, because `common` cannot see the `domain` enums. `int`/`long` fields are primitives except the nullable `durationMs`, which is `Long`. `expiresAt` is an `Instant`.

| Type | `data` fields (in order; `?` = nullable) | Emitted by |
|---|---|---|
| `RunFinished` | `runId`, `projectId`, `repoFullName`, `specSourceId?`, `status` (`SUCCESS`\|`FAILED`\|`CANCELLED`), `trigger` (`RunTrigger` name), `version?`, `durationMs?` (long), `failureCode?` | NTF-02 |
| `ApprovalRequested` | `runId`, `projectId`, `repoFullName`, `breakingChangeCount` (int) | NTF-02 |
| `PrOpened` | `runId`, `projectId`, `repoFullName`, `prNumber` (int), `prUrl` | NTF-02 |
| `ReleaseTagged` | `projectId`, `repoFullName`, `tag` (for example `sdk/v1.2.0`), `commitSha`, `prNumber` (int) | NTF-02 |
| `PublishFinished` | `publishJobId`, `projectId`, `targetId`, `registry` (`NPM`\|`PYPI`\|`MAVEN_CENTRAL`), `status` (`SUCCEEDED`\|`FAILED`), `registryUrl?`, `failureCode?` | PUB-07 |
| `InviteCreated` | `inviteId`, `email`, `role` (`ADMIN`\|`EDITOR`\|`VIEWER`), `invitedByUserId`, `expiresAt` (Instant string). Exactly these: **no token and no `tokenEnc`**. INV-02 loads `org_invites` by `inviteId` and decrypts `token_enc` | INV-01 |
| `TestNotification` | `channelId`, `requestedByUserId` | NTF-03 |

`specSourceId` stays `null` until SRC-04 starts setting it. `InviteCreated` and `TestNotification` have no project, so their `projectId()` is `null` and `data` has no `projectId` key. `orgId` in the envelope is the org that owns the event. `PublishFinished.status` is a string (`SUCCEEDED` or `FAILED`; PUB-07 emits nothing for `SKIPPED`), not a boolean.

Full record signatures for the two org-level events (the others follow the table the same way):

```java
public record InviteCreated(String id, String orgId, Instant occurredAt, String inviteId, String email,
                            String role, String invitedByUserId, Instant expiresAt) implements DomainEvent {}
public record TestNotification(String id, String orgId, Instant occurredAt, String channelId,
                               String requestedByUserId) implements DomainEvent {}
```

**Codec.** `dev.emitkit.common.events.DomainEventCodec` (final, static methods):
- `static String toJson(DomainEvent event)` produces the envelope above. It uses a `switch` over the sealed type, and it writes each field listed in the table.
- `static DomainEvent fromJson(String json)` parses the envelope. It throws `IllegalArgumentException` for an unknown `type`, or a missing `id`, `orgId`, `occurredAt` or `data`. Extra keys are ignored.
- JSON is `tools.jackson.databind.json.JsonMapper` (Jackson 3, the same as `common`).

**Outbox table** `outbox_events` (migration `V14__outbox.sql`):

```sql
CREATE TABLE outbox_events (
    id           varchar(26)  PRIMARY KEY,
    type         varchar(32)  NOT NULL CONSTRAINT outbox_events_type_check
                     CHECK (type IN ('RunFinished', 'ApprovalRequested', 'PrOpened',
                                     'ReleaseTagged', 'PublishFinished', 'InviteCreated',
                                     'TestNotification')),
    org_id       varchar(26)  NOT NULL REFERENCES organizations (id),
    payload      jsonb        NOT NULL,
    created_at   timestamptz  NOT NULL,
    published_at timestamptz,
    attempts     int          NOT NULL DEFAULT 0
);
CREATE INDEX outbox_events_unpublished_idx ON outbox_events (created_at, id) WHERE published_at IS NULL;
CREATE INDEX outbox_events_published_at_idx ON outbox_events (published_at) WHERE published_at IS NOT NULL;
```

`id` is the event id. `payload` is the whole envelope from `DomainEventCodec.toJson`.

**Publisher.** `dev.emitkit.domain.DomainEventPublisher` (`@Component`):

```java
@Transactional(propagation = Propagation.MANDATORY)
public void publish(DomainEvent event);   // inserts one outbox_events row; id = event.id(), created_at = event.occurredAt()
```

It runs only inside an existing transaction. Without one it throws `IllegalTransactionStateException`. Duplicate ids fail the insert.

**Bean registration.** Neither app component-scans `dev.emitkit.domain` today (`ApiApplication` and `WorkerApplication` scan their own packages; the domain package is registered only for JPA). A `@Component` there is therefore not a bean on its own. Register it explicitly: `EventsRabbitConfig` (api-app) carries `@Import(DomainEventPublisher.class)`, and `WorkerPersistenceConfig` (worker-app) carries the same `@Import`, so NTF-02 can publish from the worker.

**Relay.** `dev.emitkit.api.events.OutboxRelay` (api-app only):
- Confirms need `spring.rabbitmq.publisher-confirm-type: simple`. `RabbitTemplate.waitForConfirmsOrDie` inside `invoke` works only with `SIMPLE` confirms; `correlated` does not support it. Existing `JobPublisher`/`ControlPublisher` sends are unaffected.
- `@Scheduled(fixedDelay = 1000)`: in one `TransactionTemplate` transaction, `SELECT … WHERE published_at IS NULL ORDER BY created_at, id LIMIT 100 FOR UPDATE SKIP LOCKED`. For each row, in order: send with `RabbitTemplate.invoke(...)` and `waitForConfirmsOrDie(5000)`, then set `published_at = now()`. On the first send failure, call `attempts = attempts + 1`, log WARN with the event id and type (never the payload), and stop the batch. The transaction commits what it has.
- `@Scheduled(cron = "0 15 * * * *", zone = "UTC")`: `DELETE FROM outbox_events WHERE published_at < now() - interval '7 days'`.
- Delivery is at least once. A row that was never confirmed is sent again. Consumers dedupe on `id`.

## Tasks

### Task 1: Event types and JSON codec (common)

- [ ] **Step 1: Write the failing test**

```java
// backend/common/src/test/java/dev/emitkit/common/events/DomainEventCodecTest.java
@Test void runFinished_toJson_envelopeHasFixedKeysAndNullsWritten() {
  var e = new RunFinished("01HZ0000000000000000000001", "01HZ0000000000000000000002",
      Instant.parse("2026-11-29T10:15:30Z"), "01HZ0000000000000000000003",
      "01HZ0000000000000000000004", "acme/petstore-sdk", null, "SUCCESS", "MANUAL",
      "1.2.0", 1234L, null);
  assertThat(DomainEventCodec.toJson(e)).isEqualTo(
      "{\"id\":\"01HZ0000000000000000000001\",\"type\":\"RunFinished\","
      + "\"orgId\":\"01HZ0000000000000000000002\",\"occurredAt\":\"2026-11-29T10:15:30Z\","
      + "\"data\":{\"runId\":\"01HZ0000000000000000000003\","
      + "\"projectId\":\"01HZ0000000000000000000004\",\"repoFullName\":\"acme/petstore-sdk\","
      + "\"specSourceId\":null,\"status\":\"SUCCESS\",\"trigger\":\"MANUAL\","
      + "\"version\":\"1.2.0\",\"durationMs\":1234,\"failureCode\":null}}");
}
@Test void everyType_roundTripsThroughFromJson() { }
@Test void inviteCreated_dataHasExactlyFiveKeys_noToken() {
  // data keys == [inviteId, email, role, invitedByUserId, expiresAt]; projectId() == null
}
@Test void projectId_isTheComponentForProjectEvents_andNullForOrgEvents() { }
@Test void fromJson_unknownType_throwsIllegalArgument() { }
@Test void fromJson_missingOrgId_throwsIllegalArgument() { }
@Test void fromJson_ignoresUnknownKeys() { }
@Test void publishFinished_toJson_registryAndStatusAreEnumNames() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :common:test --tests '*DomainEventCodecTest'`

- [ ] **Step 3: Implement**

  - Create the seven records and `DomainEvent` exactly as in **Interfaces**. Put `package-info.java` in `events` with a one-line Javadoc.
  - `DomainEventCodec.toJson`: build a `tools.jackson.databind.node.ObjectNode` with `id`, `type` (`event.type()`), `orgId`, `occurredAt` (`toString()`), and `data`. Fill `data` by a `switch (event)` pattern match over the seven records. Write nulls with `putNull`. Serialize with a static `JsonMapper`.
  - `DomainEventCodec.fromJson`: parse, read `type`, then `switch` on it to build the record. Use `IllegalArgumentException` for every error.
  - Add `EVENTS_EXCHANGE` to `Queues`:

    ```java
    /** Topic exchange that carries domain events. Routing key = event type. */
    public static final String EVENTS_EXCHANGE = "emitkit.events";
    ```

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :common:test --tests '*DomainEventCodecTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(common): domain event types and JSON envelope"`

### Task 2: Outbox table, entity and publisher (domain)

- [ ] **Step 1: Write the failing test**

```java
// backend/domain/src/test/java/dev/emitkit/domain/DomainEventPublisherIT.java  (extends PostgresIT)
// @Import(DomainEventPublisher.class). @DataJpaTest wraps each test in a transaction, so the class is
// annotated @Transactional(propagation = Propagation.NOT_SUPPORTED) and tests open their own
// transactions with a TransactionTemplate.
@Test void publish_withoutTransaction_throwsIllegalTransactionState() { }
@Test void publish_inTransaction_writesOneUnpublishedRow() {
  // id == event.id(), type == "RunFinished", org_id == event.orgId(),
  // payload parsed as JSON equals DomainEventCodec.toJson(event) parsed as JSON (jsonb reorders keys),
  // published_at IS NULL, attempts == 0
}
@Test void rollback_removesOutboxRow() { }
@Test void duplicateEventId_failsInsert() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :domain:test --tests '*DomainEventPublisherIT'`

- [ ] **Step 3: Implement**

  - `V14__outbox.sql` exactly as in **Interfaces**.
  - `OutboxEvent extends BaseEntity`, `@Table(name = "outbox_events")`. Constructor `OutboxEvent(String id, String type, String orgId, String payload, Instant createdAt)` calls `super(id)`. `payload` is a `String` mapped with `@JdbcTypeCode(SqlTypes.JSON)` (the same as `GenerationRun.stepOutputs`). Add `void markPublished(Instant now)` and `void recordFailedAttempt()`.
  - `OutboxEventRepository extends JpaRepository<OutboxEvent, String>` with:

    ```java
    @Query(value = "SELECT * FROM outbox_events WHERE published_at IS NULL "
        + "ORDER BY created_at, id LIMIT :limit FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<OutboxEvent> lockUnpublished(@Param("limit") int limit);

    @Modifying
    @Query(value = "DELETE FROM outbox_events WHERE published_at < :cutoff", nativeQuery = true)
    int deletePublishedBefore(@Param("cutoff") Instant cutoff);
    ```
  - `DomainEventPublisher` as in **Interfaces**. It calls `outbox.save(new OutboxEvent(...))`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :domain:test --tests '*DomainEventPublisherIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): outbox table and transactional event publisher"`

### Task 3: Relay to emitkit.events with confirms (api-app, worker topology)

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/events/OutboxRelayIT.java
// A test queue is bound to emitkit.events with routing key "RunFinished".
@Test void relay_sendsEnvelopeWithMessageIdAndType_thenSetsPublishedAt() { }
@Test void crashBeforePublish_deliveredOnce() { }
// Part 1 (kill after commit, before publish): commit a row through DomainEventPublisher, never run the
// relay in that state, then run one tick of a fresh OutboxRelay (simulated restart). The test queue
// receives exactly one message whose messageId is the row id, and published_at is set.
// Part 2 (kill after the broker confirm, before published_at commits): make the transaction roll back
// after the send (a TransactionTemplate wrapper that calls status.setRollbackOnly()), then run a normal
// tick. The queue now holds two messages; both carry the same messageId, so the set of distinct
// messageIds has size 1, which is what consumers dedupe on. A third tick sends nothing.
@Test void brokerDown_keepsRow_incrementsAttempts_andPublishedAtStaysNull() { }
@Test void batchOf250_drainedInThreeTicks_inCreatedAtOrder() { }
@Test void purge_removesPublishedOlderThan7Days_keepsUnpublished() { }
// rows inserted with published_at = now() - 8 days, now() - 6 days, and NULL; purge keeps the last two.
@Test void relayLog_neverContainsPayload() { }   // broker down; captured WARN line has the id and type only
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests '*OutboxRelayIT'`

- [ ] **Step 3: Implement**

  - `application.yml` (api-app): under `spring.rabbitmq`, add `publisher-confirm-type: simple`.
  - `EventsRabbitConfig` (api-app, `@Configuration(proxyBeanMethods = false)`, `@Import(DomainEventPublisher.class)`): `@Bean Declarables eventsTopology()` returns `new Declarables(new TopicExchange(Queues.EVENTS_EXCHANGE))`. Use the same pattern as `runs/RabbitConfig`.
  - Worker `RabbitTopologyConfig`: add `new TopicExchange(Queues.EVENTS_EXCHANGE)` to the `declarables` list, with a comment that it must match api-app. Add `@Import(DomainEventPublisher.class)` to `WorkerPersistenceConfig`. In `RabbitTopologyIT`, assert that `emitkit.events` exists as a durable topic exchange.
  - `OutboxRelay` (api-app, `@Component`): fields `OutboxEventRepository`, `RabbitTemplate`, `TransactionTemplate`. There is no `Clock` bean in api-app today, so use `Instant.now()`. Methods:

    ```java
    @Scheduled(fixedDelay = 1000)
    void relay() {
      txTemplate.executeWithoutResult(status -> {
        for (OutboxEvent row : outbox.lockUnpublished(100)) {
          try {
            Message m = MessageBuilder.withBody(row.getPayload().getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setMessageId(row.getId()).setType(row.getType())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT).build();
            rabbit.invoke(t -> {
              t.send(Queues.EVENTS_EXCHANGE, row.getType(), m);
              t.waitForConfirmsOrDie(5_000);
              return null;
            });
            row.markPublished(Instant.now());
          } catch (RuntimeException e) {
            row.recordFailedAttempt();
            LOG.warn("outbox relay stopped: event {} ({})", row.getId(), row.getType(), e);
            return;
          }
        }
      });
    }

    @Scheduled(cron = "0 15 * * * *", zone = "UTC")
    void purge() {
      txTemplate.executeWithoutResult(s ->
          outbox.deletePublishedBefore(Instant.now().minus(Duration.ofDays(7))));
    }
    ```

    The logged exception must not include the payload. Use the class name only if the exception message contains payload text.
  - No ShedLock. Several api instances may relay at once. `SKIP LOCKED` keeps them apart.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests '*OutboxRelayIT' :worker-app:test --tests '*RabbitTopologyIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): relay outbox events to emitkit.events with confirms"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] `crashBeforePublish_deliveredOnce` passes (README review focus 4).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the envelope, the seven event records and their `data` fields, `DomainEventPublisher.publish`, `Queues.EVENTS_EXCHANGE`, and the `outbox_events` table.
