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
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/RabbitManagementClient.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/health/WorkerHeartbeatReader.java`
- Modify: `backend/vcs/src/main/java/dev/emitkit/vcs/ratelimit/RateLimitStore.java` (add `all()`)
- Modify: `backend/vcs/src/main/java/dev/emitkit/vcs/ratelimit/RedisRateLimitStore.java` (implement `all()` with SCAN)
- Modify: `backend/vcs/src/testFixtures/java/dev/emitkit/vcs/ratelimit/InMemoryRateLimitStore.java` (implement `all()`)
- Modify: `backend/api-app/src/main/resources/application.yml` (`emitkit.rabbitmq.management.*`)
- Modify: `frontend/openapi.json`, `frontend/src/lib/api/generated/**` (contract regeneration)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/admin/health/HLT02HealthIT.java` (Testcontainers Redis, WireMock for the RabbitMQ management API)
- Test: `backend/vcs/src/test/java/dev/emitkit/vcs/ratelimit/RedisRateLimitStoreIT.java` (extend)

## Interfaces

- **Consumes:**
  - From HLT-01: `@PlatformAdmin` (`dev.emitkit.api.admin`), the `emitkit:workers:{instanceId}` key and its JSON shape, `SandboxSlotSnapshot` (not read directly; the JSON carries it).
  - From FLAG-01: `@RequiresFlag(FeatureFlag.OPS_HEALTH)` on the controller.
  - From common: `Queues.JOBS_QUEUE`, `Queues.RETRY_QUEUES`, `Queues.DLQ`; `ErrorCode`.
  - From vcs: `RateLimitStore`, `RateLimit(limit, remaining, resetAt)`.
  - RabbitMQ management HTTP API: `GET /api/queues/%2F/{name}` returns JSON with `messages` (int) and `consumers` (int). Basic auth.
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
    - `rabbitmq.queues` lists the job queue, the three retry queues and the DLQ, in that order. When the management API fails for any queue, the whole section is `{"available": false, "queues": []}`. Other sections still return.
    - `workers` lists live heartbeats only (the key expires after 30 s), sorted by `instanceId`.
    - `sandbox` is the sum over `workers` of used, total and waiting.
    - `github` lists the **5** stored quota readings with the lowest `remaining`. Most active = most constrained. Empty list when Redis holds none.
  - Errors: `404 NOT_FOUND` for a non-admin or when `OPS_HEALTH` is off. `401` for anonymous callers.
  - `RateLimitStore.all()`: `Map<String, RateLimit>` of every stored reading keyed by user id. Redis implementation uses SCAN `ratelimit:*` (count 100) and reads each key with `get`. Fails open to an empty map on `DataAccessException`, with a WARN log. Not for hot paths.
  - Config: `emitkit.rabbitmq.management.url` (e.g. `http://rabbitmq:15672`), `emitkit.rabbitmq.management.username`, `emitkit.rabbitmq.management.password` (from env `EMITKIT_RABBITMQ_MANAGEMENT_PASSWORD`, never logged). The vhost is `/` (`%2F` in the path). Each call times out after 2 s.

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
  // WireMock: GET /api/queues/%2F/generation.jobs -> {"messages":0,"consumers":2}; other queues similar, DLQ messages 3
  // Redis: emitkit:workers:w1 = heartbeat JSON (sandboxSlotsUsed 1, total 4, waiting 0)
  // RateLimitStore: octocat remaining 412
  mockMvc.perform(get("/api/v1/admin/health").with(sessionFor(admin)))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.rabbitmq.available").value(true))
      .andExpect(jsonPath("$.rabbitmq.queues[0].name").value("generation.jobs"))
      .andExpect(jsonPath("$.rabbitmq.queues[0].consumers").value(2))
      .andExpect(jsonPath("$.rabbitmq.queues[4].messages").value(3))
      .andExpect(jsonPath("$.workers[0].instanceId").value("w1"))
      .andExpect(jsonPath("$.sandbox.total").value(4))
      .andExpect(jsonPath("$.github[0].remaining").value(412));
}
@Test void health_nonAdmin_returns404() throws Exception {
  mockMvc.perform(get("/api/v1/admin/health").with(sessionFor(user)))
      .andExpect(status().isNotFound());
}
@Test void health_flagOff_returns404_forAdmin() throws Exception {
  // FeatureFlag OPS_HEALTH disabled
  mockMvc.perform(get("/api/v1/admin/health").with(sessionFor(admin)))
      .andExpect(status().isNotFound());
}
@Test void rabbitDown_marksSectionUnavailable_andKeepsWorkers() throws Exception {
  // WireMock returns 500 for every queue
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

  - `RabbitManagementClient`: `@Component` using `RestClient` built from `emitkit.rabbitmq.management.*` (basic auth header, connect and read timeouts of 2 s). Method `QueueStats queue(String name)` calls `GET {url}/api/queues/%2F/{name}` and returns a `QueueStats(String name, long messages, int consumers)`. Throws `RestClientException` on failure. Build the URI with `URI.create(...)` so `%2F` is not double-encoded.
  - `WorkerHeartbeatReader`: SCAN `emitkit:workers:*` (count 100), GET each value, parse with the Spring `ObjectMapper` into `WorkerView`. Skip keys that vanished between SCAN and GET, and malformed JSON (log at DEBUG). Sort by `instanceId`.
  - `HealthService.health()`:
    1. Call `RabbitManagementClient.queue(...)` for `Queues.JOBS_QUEUE`, each entry of `Queues.RETRY_QUEUES`, and `Queues.DLQ`, in parallel with `CompletableFuture.supplyAsync`. Any failure gives `RabbitmqView(false, List.of())`.
    2. Read workers with `WorkerHeartbeatReader`. Sum `sandboxSlotsUsed`, `sandboxSlotsTotal`, `checksWaitingForSlot` into `SandboxTotals`.
    3. `RateLimitStore.all()`, sorted by `remaining` ascending, limited to 5, mapped to `QuotaView(userId, remaining, resetAt)`.
  - `HealthController`: `@RestController`, `@RequestMapping("/api/v1/admin/health")`, `@PlatformAdmin`, `@RequiresFlag(FeatureFlag.OPS_HEALTH)`, one `@GetMapping`. Return `HealthService.health()`. Annotate with `@Operation` and `@Tag(name = "Admin")` like the other controllers.
  - `application.yml`: the three `emitkit.rabbitmq.management.*` keys. Password from env only.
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
- [ ] PR description lists what this ticket **Produces** so HLT-03 and HLT-04 can start (the health JSON shape, `RateLimitStore.all()`, the management client).
