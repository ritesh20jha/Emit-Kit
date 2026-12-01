# HLT-02 · Queue & worker health API

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Serve `GET /api/v1/admin/health` for platform operators: RabbitMQ queue depths and consumer counts, live workers and their in-flight runs, sandbox slot totals, and the GitHub quota of the most constrained tokens.

**Lane:** API · **Depends on:** [HLT-01](HLT-01-platform-admin-heartbeat.md), [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/hlt-02`

**Spec:** v2 §8 Queue & worker health (`/admin/health`), v2 §9 (`GET /admin/health`, platform admin)

**Flag:** `OPS_HEALTH` · the endpoint returns 404 when the flag is off, for every caller.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/HealthController.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/HealthService.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/HealthResponse.java` (records: `HealthResponse`, `RabbitmqView`, `QueueView`, `WorkerView`, `SandboxTotals`, `QuotaView`)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/QueueStatsReader.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/WorkerHeartbeatReader.java`
- Modify: `backend/vcs/src/main/java/dev/emitkit/vcs/ratelimit/RateLimitStore.java` (add `all()`)
- Modify: `backend/vcs/src/main/java/dev/emitkit/vcs/ratelimit/RedisRateLimitStore.java` (implement `all()` with SCAN)
- Modify: `backend/vcs/src/testFixtures/java/dev/emitkit/vcs/ratelimit/InMemoryRateLimitStore.java` (implement `all()`)
- Modify: `frontend/openapi.json`, `frontend/src/lib/api/generated/**` (contract regeneration)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/admin/health/HLT02HealthIT.java` (Testcontainers Redis and RabbitMQ, `@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})` as the v1 ITs do)
- Test: `backend/vcs/src/test/java/dev/emitkit/vcs/ratelimit/RedisRateLimitStoreIT.java` (extend)

## Interfaces

- **Consumes:**
  - From HLT-01: `@PlatformAdmin` (`dev.emitkit.api.admin`), the `emitkit:workers:{instanceId}` key and its JSON shape, `SandboxSlotSnapshot` (not read directly; the JSON carries it).
  - From FLAG-01: `@RequiresFlag(value = FeatureFlag.OPS_HEALTH, global = true)` on the controller (the route has no `{orgId}`; the flag's global switch decides).
  - From common: `Queues.JOBS_QUEUE`, `Queues.RETRY_QUEUES`, `Queues.DLQ`; `ErrorCode`.
  - From vcs: `RateLimitStore`, `RateLimit(limit, remaining, resetAt)`.
  - RabbitMQ over AMQP, not the management HTTP API: `Channel.queueDeclarePassive(name)` returns `DeclareOk` with `getMessageCount()` and `getConsumerCount()`. The production compose runs `rabbitmq:4.4.0-alpine` **without** the management plugin on purpose (`docker-compose.prod.yml`, `rabbitmq` service comment), so an HTTP client would fail there. The api already has a `RabbitTemplate` (`runs/RabbitConfig`), and its connection settings are the existing `SPRING_RABBITMQ_*`.
  - A passive declare of a queue that does not exist closes the channel with 404, which the api treats as "section unavailable". The retry queues and the DLQ are declared by the worker (`RabbitTopologyConfig`), so the section is unavailable until a worker has started once.
- **Produces:**
  - `GET /api/v1/admin/health` (platform admin; `OPS_HEALTH`). `200` with:
    ```json
    {
      "rabbitmq": {
        "available": true,
        "queues": [
          {"name": "generation.jobs", "messages": 0, "consumers": 2},
          {"name": "generation.retry.10s", "messages": 1, "consumers": 0},
          {"name": "generation.retry.60s", "messages": 0, "consumers": 0},
          {"name": "generation.retry.300s", "messages": 0, "consumers": 0},
          {"name": "generation.dlq", "messages": 3, "consumers": 0}
        ]
      },
      "workers": [
        {
          "instanceId": "worker-7f3a-01JX...",
          "host": "worker-7f3a",
          "startedAt": "2026-11-29T10:00:00Z",
          "heartbeatAt": "2026-11-29T10:05:10Z",
          "inFlightRunIds": ["01JX..."],
          "sandboxSlotsUsed": 1,
          "sandboxSlotsTotal": 4,
          "checksWaitingForSlot": 0
        }
      ],
      "sandbox": {"used": 1, "total": 4, "waiting": 0},
      "github": [
        {"userId": "583231", "remaining": 412, "resetAt": "2026-11-29T10:40:00Z"}
      ]
    }
    ```
    - `rabbitmq.queues` lists the job queue, the three retry queues and the DLQ, in that order. When the broker call fails or times out for any queue, the whole section is `{"available": false, "queues": []}`. Other sections still return.
    - `workers` lists live heartbeats only (the key expires after 30 s), sorted by `instanceId`.
    - `sandbox` is the sum over `workers` of used, total and waiting.
    - `github` lists the **5** stored quota readings with the lowest `remaining`. Most active = most constrained. Empty list when Redis holds none.
  - Errors: `404 NOT_FOUND` for a non-admin or when `OPS_HEALTH` is off. `401` for anonymous callers.
  - `RateLimitStore.all()`: `Map<String, RateLimit>` of every stored reading keyed by user id. Redis implementation uses SCAN `ratelimit:*` (count 100), skips every key that starts with `ratelimit:token:` (TOK-02's bucket4j buckets share the `ratelimit:` prefix and are not hashes), and reads each remaining key with `get`. Fails open to an empty map on `DataAccessException`, with a WARN log. Not for hot paths.
  - `QueueStatsReader.read(String name)` → `QueueStats(String name, long messages, int consumers)` (HLT-03 does not use it; it has its own AMQP peek). No new configuration and no new credentials.

## Tasks

### Task 1: RateLimitStore.all()

- [ ] **Step 1: Write the failing test**

```java
// RedisRateLimitStoreIT (extend)
@Test void all_returnsEveryStoredReadingByUser() {
  store.record("octocat", 4100, Instant.now().plusSeconds(600));
  store.record("hubot", 12, Instant.now().plusSeconds(600));
  assertThat(store.all()).containsOnlyKeys("octocat", "hubot");
  assertThat(store.all().get("hubot").remaining()).isEqualTo(12);
}
@Test void all_ignoresTokenRateLimitBuckets() {
  // a string key "ratelimit:token:01TOK" (as TOK-02 writes) is present next to one reading: all() has only the reading, and logs no WARNING
}
@Test void all_emptyWhenNothingStored() {
  assertThat(store.all()).isEmpty();
}
@Test void all_failsOpenToEmptyOnRedisOutage() {
  // Redis stopped: all() returns empty and logs a WARNING, does not throw
  assertThat(store.all()).isEmpty();
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :vcs:test --tests 'dev.emitkit.vcs.ratelimit.RedisRateLimitStoreIT'`

- [ ] **Step 3: Implement**

  - `RateLimitStore`: `Map<String, RateLimit> all();` with the Javadoc in **Produces**.
  - `RedisRateLimitStore.all()`: `try (Cursor<String> keys = redis.scan(ScanOptions.scanOptions().match("ratelimit:*").count(100).build()))`, then for each key strip the `ratelimit:` prefix and call `get(userId)`, collecting present values into a `LinkedHashMap`. Catch `DataAccessException`, log at WARNING (same style as `get`), and return `Map.of()`.
  - `InMemoryRateLimitStore` (testFixtures): return a copy of its map.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :vcs:test --tests 'dev.emitkit.vcs.ratelimit.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(vcs): RateLimitStore.all() for the health page"`

### Task 2: Health service and endpoint

- [ ] **Step 1: Write the failing test**

```java
@Test void health_returnsRabbitQueuesWorkersSandboxAndQuota() {
  // RabbitMQ container: declare generation.jobs (one test consumer attached), the three retry queues and generation.dlq; publish 3 messages to the DLQ (RabbitAdmin in the test)
  // Redis: emitkit:workers:w1 = heartbeat JSON (sandboxSlotsUsed 1, total 4, waiting 0)
  // RateLimitStore: octocat remaining 412
  mockMvc.perform(get("/api/v1/admin/health").with(sessionFor(admin)))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.rabbitmq.available").value(true))
      .andExpect(jsonPath("$.rabbitmq.queues[0].name").value("generation.jobs"))
      .andExpect(jsonPath("$.rabbitmq.queues[0].consumers").value(1))
      .andExpect(jsonPath("$.rabbitmq.queues[4].messages").value(3))
      .andExpect(jsonPath("$.workers[0].instanceId").value("w1"))
      .andExpect(jsonPath("$.sandbox.total").value(4))
      .andExpect(jsonPath("$.github[0].remaining").value(412));
}
@Test void health_nonAdmin_returns404() throws Exception {
  mockMvc.perform(get("/api/v1/admin/health").with(sessionFor(user)))
      .andExpect(status().isNotFound());
}
@Test void rabbitSlow_sectionUnavailableWithin3Seconds() { /* the broker call is cut at 2 s; the other sections still return */ }
@Test void health_flagOff_returns404_forAdmin() throws Exception {
  // OPS_HEALTH off: @Import(FlagTestSupport.class) and FlagSwitch.set(OPS_HEALTH, false) (FLAG-01); no hand-written FeatureFlags
  mockMvc.perform(get("/api/v1/admin/health").with(sessionFor(admin)))
      .andExpect(status().isNotFound());
}
@Test void rabbitDown_marksSectionUnavailable_andKeepsWorkers() throws Exception {
  // the retry and DLQ queues are not declared (a worker never started): passive declare fails with 404
  mockMvc.perform(get("/api/v1/admin/health").with(sessionFor(admin)))
      .andExpect(jsonPath("$.rabbitmq.available").value(false))
      .andExpect(jsonPath("$.rabbitmq.queues").isEmpty())
      .andExpect(jsonPath("$.workers[0].instanceId").value("w1"));
}
@Test void github_showsFiveMostConstrained() {
  // store holds 7 readings with remaining 900,800,...,300 -> returns 300,400,500,600,700
  assertThat(service.health().github()).extracting(QuotaView::remaining)
      .containsExactly(300, 400, 500, 600, 700);
}
@Test void sandboxTotals_sumWorkers() {
  // two workers: used 1/4 waiting 0; used 3/4 waiting 2 -> used 4, total 8, waiting 2
  assertThat(service.health().sandbox()).isEqualTo(new SandboxTotals(4, 8, 2));
}
@Test void malformedHeartbeat_isSkipped() {
  // key holds "not json": not listed, no error
  assertThat(service.health().workers()).isEmpty();
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.health.HLT02HealthIT'`

- [ ] **Step 3: Implement**

  - `QueueStatsReader`: `@Component` taking `RabbitTemplate`. `QueueStats read(String name)` runs `rabbitTemplate.execute(channel -> { DeclareOk ok = channel.queueDeclarePassive(name); return new QueueStats(name, ok.getMessageCount(), ok.getConsumerCount()); })`. It throws the `AmqpException` unchanged.
  - `WorkerHeartbeatReader`: SCAN `emitkit:workers:*` (count 100), GET each value, parse with the Spring `ObjectMapper` into `WorkerView`. Skip keys that vanished between SCAN and GET, and malformed JSON (log at DEBUG). Sort by `instanceId`.
  - `HealthService.health()`:
    1. Call `QueueStatsReader.read(...)` for `Queues.JOBS_QUEUE`, each entry of `Queues.RETRY_QUEUES`, and `Queues.DLQ`, one after the other inside one `CompletableFuture.supplyAsync(...).orTimeout(2, SECONDS)`. Any failure or timeout gives `RabbitmqView(false, List.of())`. (A passive declare of a missing queue closes its channel and Spring AMQP logs that at ERROR; the section is unavailable and nothing else is affected.)
    2. Read workers with `WorkerHeartbeatReader`. Sum `sandboxSlotsUsed`, `sandboxSlotsTotal`, `checksWaitingForSlot` into `SandboxTotals`.
    3. `RateLimitStore.all()`, sorted by `remaining` ascending, limited to 5, mapped to `QuotaView(userId, remaining, resetAt)`.
  - `HealthController`: `@RestController`, `@RequestMapping("/api/v1/admin/health")`, `@PlatformAdmin`, `@RequiresFlag(value = FeatureFlag.OPS_HEALTH, global = true)` (the route has no org variable, so FLAG-01's startup route check rejects a non-global flag), one `@GetMapping`. Return `HealthService.health()`. Annotate with `@Operation` and `@Tag(name = "Admin")` like the other controllers.
  - Contract: run `scripts/export-openapi.sh` and `pnpm gen:api` in this PR.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.health.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): GET /api/v1/admin/health behind OPS_HEALTH"`

---

## Done when

- [ ] All tasks above are committed on `ticket/hlt-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The endpoint is 404 with `OPS_HEALTH` off and for non-admins; with the flag on and the admin flag set it returns the JSON in **Produces**.
- [ ] The OpenAPI export and TS client are regenerated in this PR.
- [ ] PR description lists what this ticket **Produces** so HLT-03 and HLT-04 can start (the health JSON shape, `RateLimitStore.all()`) and states that no RabbitMQ management plugin is needed.
