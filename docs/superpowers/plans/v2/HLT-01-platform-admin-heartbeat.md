# HLT-01 · Platform admin flag + worker heartbeats

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the platform-operator flag on users with a `@PlatformAdmin` guard that answers 404 to everyone else, and have each worker publish a 10-second heartbeat to Redis that the health API can read.

**Lane:** CORE · **Depends on:** — · **Size budget:** ~500 changed lines (hard limit 1000) · **Branch:** `ticket/hlt-01`

**Spec:** v2 §8 Queue & worker health (`/admin/health`, `users.is_platform_admin`, heartbeat in Redis every 10 s with 30 s TTL)

**Flag:** none. The guard is a server rule for platform operators, not a feature. The routes that use it are behind `OPS_HEALTH` in HLT-02 and HLT-03.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V24__platform_admin.sql`
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/User.java` (add `platformAdmin` field, read-only getter `isPlatformAdmin()`)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/PlatformAdmin.java` (annotation)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/PlatformAdminInterceptor.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/admin/PlatformAdminWebConfig.java` (registers the interceptor for `/api/v1/admin/**`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/me/MeResponse.java` (add `isPlatformAdmin`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/me/MeController.java` (fill `isPlatformAdmin`)
- Modify: `frontend/openapi.json`, `frontend/src/lib/api/generated/**` (contract regeneration, `scripts/export-openapi.sh`)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/heartbeat/WorkerHeartbeat.java`
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/heartbeat/WorkerInstanceId.java`
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/SandboxSlots.java` (interface)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/SandboxSlotSnapshot.java` (record)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/DockerSandboxRunner.java` (implements `SandboxSlots`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/CancellationRegistry.java` (`begin(runId)`, `activeRunIds()`; `release` also forgets the active run)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/PipelineRunner.java` (`run` calls `cancellation.begin(runId)` first; its existing `finally` already calls `cancellation.release(runId)`)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/HLT01PlatformAdminIT.java` (extends `PostgresIT`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/admin/HLT01PlatformAdminGuardIT.java`
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/heartbeat/HLT01HeartbeatIT.java` (Testcontainers Redis, same container setup as `WRK02RunLoggerIT`)

## Interfaces

- **Consumes:** `users` (V1), `organizations` (V1), `User` entity (BaseEntity), `EmitKitUser` principal and `@CurrentUser` (api-app auth), `AppException` and `ErrorCode.NOT_FOUND` (common), `DockerSandboxRunner` (worker sandbox package), `CancellationRegistry` (worker pipeline package), `StringRedisTemplate` (already a bean in both apps), `Ids.newUlid()` (common).
- **Produces:**
  - Migration `V24__platform_admin.sql`:
    ```sql
    ALTER TABLE users ADD COLUMN is_platform_admin boolean NOT NULL DEFAULT false;
    ```
    No organization row is added. Platform-scope audit rows use `audit_events.org_id = NULL` (AUD-01), so no reserved org is needed.
  - `@PlatformAdmin`: a type- or method-level annotation (`@Retention(RUNTIME)`, `@Target({TYPE, METHOD})`) in `dev.emitkit.api.admin`.
  - Guard behaviour: a request whose handler carries `@PlatformAdmin`, from a user whose `is_platform_admin` is false, gets **404** with `code` `NOT_FOUND` (RFC 9457). The response is the same as for a missing resource, so the endpoint does not reveal itself. An anonymous request follows the normal auth rules (401) and never reaches the guard.
  - `GET /api/v1/me` response gains the field `isPlatformAdmin` (boolean, required): `{"id": "...", "login": "...", "name": null, "avatarUrl": "...", "orgs": [...], "isPlatformAdmin": false}`.
  - Java: `User.isPlatformAdmin()` (getter only; the app never writes the column).
  - Heartbeat key `emitkit:workers:{instanceId}`, value is a JSON string, expires 30 s after the last write. Written every 10 s.
    ```json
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
    ```
    `instanceId` = `host + "-" + ULID`, generated once at startup by `WorkerInstanceId`. `host` = `InetAddress.getLocalHost().getHostName()`, or `"unknown"` on failure.
  - `SandboxSlots` interface: `SandboxSlotSnapshot snapshot()`. `SandboxSlotSnapshot(int used, int total, int waiting)` where `used = total - permits.availablePermits()`, `total = maxConcurrent`, `waiting = permits.getQueueLength()`.
  - `CancellationRegistry.begin(String runId)` and `activeRunIds()`: `Set<String>` copy of the runs that were `begin`-ed and not yet `release`-d. Do not use `add(runId)` for this: it records a cancel request, not a running run. The registry is a bean only when `emitkit.worker.pipeline.enabled=true`.

## Tasks

### Task 1: Migration V24 and User flag

- [ ] **Step 1: Write the failing test**

```java
@Test void newUserIsNotPlatformAdmin() {
  User u = users.save(new User(/* github id 1001, login "ops" */));
  em.flush(); em.clear();
  assertThat(users.findById(u.getId())).get().extracting(User::isPlatformAdmin).isEqualTo(false);
}
@Test void platformAdminFlagIsSetBySql() {
  // UPDATE users SET is_platform_admin = true WHERE id = :id via native query
  em.clear();
  assertThat(users.findById(id)).get().extracting(User::isPlatformAdmin).isEqualTo(true);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :domain:test --tests 'dev.emitkit.domain.HLT01PlatformAdminIT'`

- [ ] **Step 3: Implement**

  - Write `V24__platform_admin.sql` as in **Produces**, with a header comment that names v2 §8 and says the flag is set by hand (runbook line: `UPDATE users SET is_platform_admin = true WHERE login = '<login>';`).
  - Add to `User`: `@Column(name = "is_platform_admin", nullable = false) private boolean platformAdmin;` and `public boolean isPlatformAdmin() { return platformAdmin; }`. No setter. The column default makes new rows false.
  - Add a runbook line in `docs/runbooks/` only if the directory already exists; otherwise put the SQL in the migration header comment.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :domain:test --tests 'dev.emitkit.domain.HLT01PlatformAdminIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): users.is_platform_admin flag"`

### Task 2: @PlatformAdmin guard and /me flag

- [ ] **Step 1: Write the failing test**

```java
@Test void adminRoute_nonAdmin_returns404() throws Exception {
  // user with is_platform_admin = false, valid session
  mockMvc.perform(get("/api/v1/admin/probe").with(sessionFor(user)))
      .andExpect(status().isNotFound())
      .andExpect(jsonPath("$.code").value("NOT_FOUND"));
}
@Test void adminRoute_platformAdmin_passes() throws Exception {
  // user with is_platform_admin = true; probe controller returns 200
  mockMvc.perform(get("/api/v1/admin/probe").with(sessionFor(admin)))
      .andExpect(status().isOk());
}
@Test void adminRoute_anonymous_returns401() throws Exception {
  mockMvc.perform(get("/api/v1/admin/probe")).andExpect(status().isUnauthorized());
}
@Test void me_exposesIsPlatformAdmin() throws Exception {
  mockMvc.perform(get("/api/v1/me").with(sessionFor(admin)))
      .andExpect(jsonPath("$.isPlatformAdmin").value(true));
}
@Test void me_nonAdmin_isPlatformAdminFalse() throws Exception {
  mockMvc.perform(get("/api/v1/me").with(sessionFor(user)))
      .andExpect(jsonPath("$.isPlatformAdmin").value(false));
}
```

  The test uses a test-only `@RestController` `ProbeController` under `/api/v1/admin/probe` with `@PlatformAdmin` on the class. Put it in the test sources.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.HLT01PlatformAdminGuardIT'`

- [ ] **Step 3: Implement**

  - `PlatformAdmin`: annotation as in **Produces**.
  - `PlatformAdminInterceptor implements HandlerInterceptor`. In `preHandle`, if `handler` is a `HandlerMethod`, look for `@PlatformAdmin` on the method, then on the bean type. If found, load the current user (`@CurrentUser` principal's `userId()` through `UserRepository.findById`). If the user is missing or `!isPlatformAdmin()`, throw `new AppException(ErrorCode.NOT_FOUND, "not found")`. The existing `ProblemDetailsAdvice` renders it as 404. Return `true` otherwise.
  - Read the principal from `SecurityContextHolder` (as the existing `@CurrentUser` resolver does) because an interceptor has no argument resolver. Check how `CurrentUser` resolves the principal before writing this, and reuse that helper rather than adding a second one.
  - `PlatformAdminWebConfig implements WebMvcConfigurer`: `addInterceptors` registers the interceptor for `/api/v1/admin/**`.
  - `MeResponse`: add the component `@Schema(requiredMode = REQUIRED) boolean isPlatformAdmin` as the last component. `MeController.me` passes `user.isPlatformAdmin()`.
  - Contract: run `scripts/export-openapi.sh` and regenerate the TypeScript client (`pnpm gen:api` in `frontend/`) in this PR. `MeResponse` changed.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.admin.*' --tests 'dev.emitkit.api.me.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): @PlatformAdmin guard and isPlatformAdmin on /me"`

### Task 3: Worker heartbeat

- [ ] **Step 1: Write the failing test**

```java
@Test void heartbeatWritesJsonWithTtl30s() {
  heartbeat.beat();
  String key = "emitkit:workers:" + instanceId;
  assertThat(redis.getExpire(key)).isBetween(1L, 30L);
  JsonNode v = json.readTree(redis.opsForValue().get(key));
  assertThat(v.get("instanceId").asText()).isEqualTo(instanceId);
  assertThat(v.get("sandboxSlotsTotal").asInt()).isEqualTo(4);
}
@Test void heartbeatListsInFlightRunIds() {
  registry.begin("01JRUNA"); registry.begin("01JRUNB");
  heartbeat.beat();
  assertThat(readValue().get("inFlightRunIds")).extracting(JsonNode::asText)
      .containsExactlyInAnyOrder("01JRUNA", "01JRUNB");
}
@Test void heartbeatReportsSandboxSlotsAndWaiters() {
  // 4 permits, 1 held, 2 waiting
  heartbeat.beat();
  JsonNode v = readValue();
  assertThat(v.get("sandboxSlotsUsed").asInt()).isEqualTo(1);
  assertThat(v.get("checksWaitingForSlot").asInt()).isEqualTo(2);
}
@Test void releasedRun_leavesTheInFlightList() { /* begin then release: activeRunIds() is empty; a cancel-only add() never appears */ }
@Test void noPipelineBean_reportsEmptyInFlightList() { /* pipeline disabled: no CancellationRegistry bean, heartbeat still written */ }
@Test void noSandboxBean_reportsZeroSlots() {
  // context without SandboxSlots bean
  heartbeat.beat();
  assertThat(readValue().get("sandboxSlotsTotal").asInt()).isZero();
}
@Test void instanceIdIsStableForTheProcess() {
  assertThat(workerInstanceId.value()).isEqualTo(workerInstanceId.value());
  assertThat(workerInstanceId.value()).startsWith(hostName + "-");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests 'dev.emitkit.worker.heartbeat.HLT01HeartbeatIT'`

- [ ] **Step 3: Implement**

  - `WorkerInstanceId`: a `@Component` holding `value` = `host + "-" + Ids.newUlid()`, computed once in the constructor. `host` comes from `InetAddress.getLocalHost().getHostName()`, falling back to `"unknown"` on `UnknownHostException`. Keep `startedAt` = `Instant.now()` at construction.
  - `SandboxSlots` and `SandboxSlotSnapshot` as in **Produces**. `DockerSandboxRunner implements SandboxSlots` and returns the snapshot from its `permits` semaphore and `properties.maxConcurrent()`.
  - `CancellationRegistry.activeRunIds()`: keep a `Set<String> active = ConcurrentHashMap.newKeySet()`, updated in `add` and `release`. Return `Set.copyOf(active)`.
  - `WorkerHeartbeat` `@Component`, gated like `PipelineRunner` (`@ConditionalOnProperty(prefix = "emitkit.worker.heartbeat", name = "enabled", havingValue = "true", matchIfMissing = true)`). Constructor takes `StringRedisTemplate`, `WorkerInstanceId`, `ObjectProvider<CancellationRegistry>`, `ObjectProvider<SandboxSlots>`, `ObjectMapper` (the worker's Jackson 3 `tools.jackson` one; check which `ObjectMapper`/`JsonMapper` bean the worker has). There is no `InstantSource` bean in the worker: use `Instant.now()` for `heartbeatAt`. `@Scheduled(fixedRate = 10_000)` method `beat()`:
    1. Build the JSON fields in **Produces**. With no `SandboxSlots` bean, use `0, 0, 0`; with no `CancellationRegistry` bean, `inFlightRunIds` is `[]`.
    2. `redis.opsForValue().set("emitkit:workers:" + id, json, Duration.ofSeconds(30))`.
    3. On `DataAccessException`, log a WARN and return. The heartbeat must never fail the worker.
  - `@EnableScheduling` is already on `SandboxConfig` in the worker sandbox package, so no change is needed there.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests 'dev.emitkit.worker.heartbeat.*' --tests 'dev.emitkit.worker.sandbox.*' --tests 'dev.emitkit.worker.pipeline.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): 10s heartbeat to Redis with sandbox slots and in-flight runs"`

---

## Done when

- [ ] All tasks above are committed on `ticket/hlt-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] Non-admins get 404 on every `/api/v1/admin/**` route. The `/me` response adds `isPlatformAdmin` and the OpenAPI export and TS client are regenerated in this PR.
- [ ] After a worker stops, its heartbeat key expires within 30 s.
- [ ] PR description lists what this ticket **Produces** so HLT-02 and HLT-03 can start (the guard annotation, the heartbeat key and JSON shape, `SandboxSlotSnapshot`, `CancellationRegistry.activeRunIds()`).
