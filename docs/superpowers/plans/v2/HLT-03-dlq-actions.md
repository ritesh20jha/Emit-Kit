# HLT-03 · DLQ actions: list, requeue, discard

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let platform operators list dead-lettered jobs, requeue one, or discard one, each action audited at platform scope (`org_id` NULL).

**Lane:** API · **Depends on:** [HLT-02](HLT-02-health-api.md), [AUD-01](AUD-01-audit-core.md) · **Size budget:** ~500 changed lines (hard limit 1000) · **Branch:** `ticket/hlt-03`

**Spec:** v2 §8 DLQ actions (list, requeue, discard; each audited with `actor_type=USER` at platform scope), v2 §9 (`GET/POST /admin/dlq…`)

**Flag:** `OPS_HEALTH` · every route returns 404 with the flag off.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/DlqController.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/DlqService.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/DlqMessageView.java` (records: `DlqListResponse`, `DlqMessageView`, `DlqActionRequest`, `DlqActionResponse`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/admin/health/HLT03DlqIT.java` (Testcontainers RabbitMQ, `@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})` as the v1 ITs do; the test declares `generation.dlq` and the jobs topology itself)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/admin/health/DlqMessageIdTest.java`
- Modify: `frontend/openapi.json`, `frontend/src/lib/api/generated/**` (contract regeneration)

## Interfaces

- **Consumes:**
  - From HLT-02: the `dev.emitkit.api.admin.health` package and the decision that RabbitMQ is read over AMQP (the production broker has no management plugin). This ticket uses no HTTP client either.
  - From HLT-01: `@PlatformAdmin`.
  - From AUD-01: `AuditRecorder.record(@Nullable String orgId, String action, @Nullable String targetType, @Nullable String targetId, Map<String, ?> metadata)`, `MANDATORY` propagation, so it must run inside a transaction. The `@Audited` aspect is not used, because the platform actions have no org argument to resolve. `audit_events.org_id` is nullable, and `NULL` means platform scope.
  - From common: `Queues.DLQ` (`generation.dlq`), `Queues.JOBS_EXCHANGE`, `Queues.JOBS_ROUTING_KEY`, `ErrorCode`.
- **Produces:**
  - Allowed queues: `DlqService.ROUTES`, a `Map<String, Route>` with one entry, `Queues.DLQ → Route(Queues.JOBS_EXCHANGE, Queues.JOBS_ROUTING_KEY)`. Any other name gets `404 NOT_FOUND`. PUB-04's `publish.dlq` is not served until its owner adds `"publish.dlq" → Route("emitkit.publish", "publish")` to the map (reported to the lead).
  - `GET /api/v1/admin/dlq?queue=generation.dlq` returns `200`:
    ```json
    {
      "queue": "generation.dlq",
      "truncated": false,
      "messages": [
        {
          "messageId": "3f9c0a1b2d4e5f60718293a4b5c6d7e8",
          "runId": "01JX...",
          "deathReason": "rejected",
          "deathCount": 3,
          "exchange": "emitkit.jobs",
          "routingKey": "generation",
          "headers": {"x-attempt": "3"}
        }
      ]
    }
    ```
    Peeks up to **50** messages over AMQP (`truncated` is true when exactly 50 came back). A peek takes the messages with `basicGet(queue, false)` on a private channel and closes that channel, which returns every unacked message to the queue; nothing is acked or dropped. Redelivery flags on those messages become `true`. A missing `queue` is `400 VALIDATION_FAILED`.
  - `POST /api/v1/admin/dlq/{queue}/requeue` and `POST /api/v1/admin/dlq/{queue}/discard`, body `{"messageId": "3f9c..."}`. `200` with `{"queue": "generation.dlq", "messageId": "3f9c...", "action": "REQUEUED"}` or `"DISCARDED"`. `404 NOT_FOUND` when the id is not among the first 1000 messages of the queue.
  - **Message id:** `properties.message_id` when non-empty, else the first 32 hex characters of SHA-256 over the raw payload bytes. The id is stable across peeks as long as the message is unchanged.
  - **Run id:** the `runId` field of the JSON payload, or `null` when the payload is not JSON or has no such field.
  - **Death reason:** `reason` of the first `x-death` entry, or `null`. **Death count:** the sum of `count` across `x-death` entries, or `0`.
  - **Requeue:** publishes the payload to the queue's route (for the DLQ, `Queues.JOBS_EXCHANGE` with `Queues.JOBS_ROUTING_KEY`), copies the message properties (including `message_id`) with the `x-death` header removed, waits for the publisher confirm, then acks the DLQ message. No-loss order: publish and confirm first, ack second. A crash between the two leaves the job in both queues (delivered twice, which the pipeline tolerates as a redelivery); it never leaves it in neither. A failed publish or confirm leaves the message in the DLQ.
  - **Discard:** acks the DLQ message. Every other message the lookup touched is returned to the queue unchanged.
  - **Audit:** `AuditRecorder.record(null, "dlq.requeue" | "dlq.discard", "DLQ_MESSAGE", messageId, metadata)` with `metadata = {"queue": "generation.dlq", "runId": <runId or null>}`. The recorder resolves the actor from the signed-in `EmitKitUser`, so the row has `actor_type = USER` and `actor_id` = the operator's user id, with `org_id` NULL (platform scope).
  - Errors: `404 NOT_FOUND` for a non-admin, a disabled flag, or an unknown queue or message id. `401` for anonymous callers.

## Tasks

### Task 1: List DLQ messages

- [ ] **Step 1: Write the failing test**

```java
@Test void list_returnsPeekedMessagesWithRunIdAndDeathReason() throws Exception {
  // RabbitMQ container: publish one message to generation.dlq:
  //   payload {"runId":"01JXRUN1","kind":"generation"}, message_id "m-1",
  //   headers x-death [{"reason":"rejected","count":3,"exchange":"emitkit.jobs","routing-keys":["generation"]}]
  mockMvc.perform(get("/api/v1/admin/dlq").param("queue", "generation.dlq").with(sessionFor(admin)))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.messages[0].messageId").value("m-1"))
      .andExpect(jsonPath("$.messages[0].runId").value("01JXRUN1"))
      .andExpect(jsonPath("$.messages[0].deathReason").value("rejected"))
      .andExpect(jsonPath("$.messages[0].deathCount").value(3))
      .andExpect(jsonPath("$.truncated").value(false));
}
@Test void list_returnsAtMost50AndSetsTruncated() { /* 60 messages in the DLQ: 50 listed, truncated true */ }
@Test void list_leavesTheQueueUnchanged() { /* after two peeks the DLQ still holds the same messages, same count and order */ }
@Test void list_unknownQueue_returns404() throws Exception {
  mockMvc.perform(get("/api/v1/admin/dlq").param("queue", "generation.jobs").with(sessionFor(admin)))
      .andExpect(status().isNotFound());
}
@Test void list_missingQueueParam_returns400() throws Exception {
  mockMvc.perform(get("/api/v1/admin/dlq").with(sessionFor(admin)))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
}
@Test void list_nonPayloadJson_runIdNull() { /* payload "not json" -> runId null, no error */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.health.HLT03DlqIT'`

- [ ] **Step 3: Implement**

  - `DlqService.peek(queue)`: `Connection c = rabbitTemplate.getConnectionFactory().createConnection(); Channel ch = c.createChannel(false)` in try-with-resources, `basicGet(queue, false)` up to 50 times (stop on null), keep each `GetResponse` as `PeekedMessage(byte[] body, String messageId, Map<String,Object> headers, String exchange, String routingKey)`. Closing the channel returns the unacked messages to the queue. Both list and the actions run under one `ReentrantLock` in the service, so two requests on one api instance do not see each other's held messages.
  - `DlqService.list(queue)`: build `DlqMessageView` from each `PeekedMessage` using the rules in **Produces**. Headers shown are every header except `x-death`, as strings.
  - `DlqController`: `@PlatformAdmin`, `@RequiresFlag(value = FeatureFlag.OPS_HEALTH, global = true)` (no org variable on these routes), `@RequestMapping("/api/v1/admin/dlq")`. Validate the queue against the allowed set in `DlqService`. Throw `AppException(ErrorCode.NOT_FOUND, ...)` for unknown queues.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.health.HLT03DlqIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): list dead-lettered jobs with run id and death reason"`

### Task 2: Message id rule

- [ ] **Step 1: Write the failing test**

```java
@Test void messageIdUsesAmqpMessageIdWhenPresent() {
  assertThat(DlqService.messageId("m-1", "{}".getBytes())).isEqualTo("m-1");
}
@Test void messageIdFallsBackToSha256OfPayload() {
  // sha256("hello") = 2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824
  assertThat(DlqService.messageId(null, "hello".getBytes()))
      .isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e");
}
@Test void blankMessageIdFallsBack() {
  assertThat(DlqService.messageId("", "hello".getBytes()))
      .isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.health.DlqMessageIdTest'`

- [ ] **Step 3: Implement** `static String messageId(String amqpMessageId, byte[] payload)` in `DlqService`: returns the AMQP id when not blank, else the first 32 hex chars of `MessageDigest.getInstance("SHA-256")` over the payload. Use `HexFormat.of().formatHex`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.health.DlqMessageIdTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): stable DLQ message ids"`

### Task 3: Requeue and discard, audited

- [ ] **Step 1: Write the failing test**

```java
@Test void requeue_publishesToJobsQueueAndAcksDlq() throws Exception {
  // Publish one message to generation.dlq with message_id "m-1", payload {"runId":"01JXRUN1"}
  mockMvc.perform(post("/api/v1/admin/dlq/generation.dlq/requeue")
          .contentType(APPLICATION_JSON).content("{\"messageId\":\"m-1\"}")
          .with(sessionFor(admin)))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.action").value("REQUEUED"));
  // generation.jobs now holds one message with body {"runId":"01JXRUN1"} and message_id "m-1"
  // generation.dlq is empty
}
@Test void requeue_dropsXDeathHeaderOnTheNewMessage() { /* header x-death absent on the job-queue message */ }
@Test void requeue_publishFails_messageStaysInDlqAndNoAuditRow() { /* delete the jobs exchange first: the publish fails, the DLQ still holds the message, audit_events has no row */ }
@Test void actionOnSecondOfThree_otherTwoStayInOrder() { /* ids a, b, c: discard b -> the DLQ holds a then c; no message is lost or duplicated */ }
@Test void concurrentRequeueOfTheSameMessage_publishesOnce() { /* two parallel requests: one 200, one 404; generation.jobs holds one message */ }
@Test void discard_acksAndRemovesTheMessage() throws Exception {
  mockMvc.perform(post("/api/v1/admin/dlq/generation.dlq/discard")
          .contentType(APPLICATION_JSON).content("{\"messageId\":\"m-1\"}")
          .with(sessionFor(admin)))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.action").value("DISCARDED"));
  // generation.dlq is empty; generation.jobs is empty
}
@Test void unknownMessageId_returns404AndLeavesQueueIntact() throws Exception {
  mockMvc.perform(post("/api/v1/admin/dlq/generation.dlq/discard")
          .contentType(APPLICATION_JSON).content("{\"messageId\":\"nope\"}")
          .with(sessionFor(admin)))
      .andExpect(status().isNotFound());
  // the one message is still in generation.dlq
}
@Test void requeue_writesPlatformScopeAuditRow() throws Exception {
  // after requeue:
  // audit_events row: org_id NULL, actor_type 'USER', action 'dlq.requeue',
  // target_type 'DLQ_MESSAGE', target_id 'm-1', metadata.queue 'generation.dlq', metadata.runId '01JXRUN1'
}
@Test void auditFailure_rollsBackTheAmqpAck() throws Exception {
  // AuditRecorder.record throws inside the transaction -> the message is still in generation.dlq
}
@Test void unknownQueueOnAction_returns404() throws Exception {
  mockMvc.perform(post("/api/v1/admin/dlq/generation.jobs/discard")
          .contentType(APPLICATION_JSON).content("{\"messageId\":\"m-1\"}")
          .with(sessionFor(admin)))
      .andExpect(status().isNotFound());
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.health.HLT03DlqIT'`

- [ ] **Step 3: Implement**

  - `DlqService` methods `requeue(queue, messageId, operatorUserId)` and `discard(...)`, both `@Transactional` (`org.springframework.transaction.annotation.Transactional`). The order inside the transaction is fixed:
    1. Write the audit row with `AuditRecorder.record(null, action, "DLQ_MESSAGE", messageId, metadata)`. Use a `HashMap` for `metadata`, because `runId` can be null and `Map.of` rejects nulls.
    2. Do the AMQP work on one private channel (`createConnection().createChannel(false)`, closed in `finally`; not the template's shared channel, because `confirmSelect` changes channel state). Call `channel.basicGet(queue, false)` in a loop, up to 1000 messages, and **do not nack the ones that do not match**: nacking with requeue would put the message back at once and the next `basicGet` would return it again. Keep them unacked; closing the channel in `finally` returns them all to the queue in order. On the first message whose `messageId(...)` matches, do the action (requeue: `confirmSelect` once, `basicPublish` to the queue's route with the copied properties, `waitForConfirmsOrDie(5000)`, then `basicAck(tag, false)`; discard: `basicAck(tag, false)`) and stop.
    3. If no message matches, throw `AppException(ErrorCode.NOT_FOUND, "message not in the first 1000")`. The transaction rolls back, so the audit row is removed.
  - The audit row is written first so that an audit failure stops the AMQP work. An AMQP failure rolls back the audit row. The only gap is a failure between the broker ack and the DB commit. Log that case at ERROR with the message id, and accept it.
  - Requeue copies `AMQP.BasicProperties` from the delivery with the `x-death` header removed. Keep the body bytes unchanged.
  - `DlqController`: `POST /{queue}/requeue` and `POST /{queue}/discard`, body `DlqActionRequest(@NotBlank String messageId)`. Map the result to `DlqActionResponse`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.health.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): requeue and discard DLQ messages, audited"`

---

## Done when

- [ ] All tasks above are committed on `ticket/hlt-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] Each action leaves exactly one `audit_events` row with `org_id` NULL (platform scope), and a failed action leaves none.
- [ ] The OpenAPI export and TS client are regenerated in this PR.
- [ ] PR description lists what this ticket **Produces** so HLT-04 can start (the three DLQ routes, the list and action JSON shapes, the message id rule, the allowed queue set).
