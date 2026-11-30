# SCH-02 · Scheduler: fire due schedules

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an api-app job, under ShedLock, that runs every 30 s, claims due `run_schedules` rows and creates one `SCHEDULE` run per due row, passing `skipIfUnchanged` in the job message.

**Lane:** API · **Depends on:** [SCH-01](SCH-01-schedules-api.md), [SRC-03](SRC-03-scope-endpoints-by-source.md), [RUN-06](RUN-06-run-model-v2.md) · **Size budget:** ~500 changed lines (hard limit 1000) · **Branch:** `ticket/sch-02`

**Spec:** v2 §5.1 · **Flag:** `SCHEDULES` (checked per org inside the job; no route)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/api-app/src/main/java/dev/emitkit/api/schedules/ScheduleRunner.java` (the `@Scheduled` + `@SchedulerLock` job)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/schedules/ScheduleFiring.java` (claims rows and fires one row per transaction)
- Modify: `backend/common/src/main/java/dev/emitkit/common/messaging/GenerationJob.java` (adds `skipIfUnchanged`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/JobPublisher.java` (overload that takes the flag)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunService.java` (new `createScheduled`, shares the run-building code with `create`)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/RunScheduleRepository.java` (claim query, see Interfaces)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/schedules/SCH02SchedulerIT.java` (`@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})`)
- Test: `backend/common/src/test/java/dev/emitkit/common/messaging/GenerationJobTest.java`

## Interfaces
- **Consumes:**
  - From SCH-01: entity `RunSchedule` and table `run_schedules`; `CronSchedule.normalize`, `CronSchedule.zone`, `CronSchedule.nextFires(cron6, zone, after, count)`; the `InstantSource` bean from `ScheduleConfig`.
  - From SRC-03: `RunService` create path takes the `SpecSource` (`SpecSourceRepository.findById`).
  - From RUN-06: `RunTrigger.SCHEDULE`.
  - From FLAG-01: `FeatureFlags.isEnabled(FeatureFlag.SCHEDULES, orgId)`.
  - Existing: `ShedLock` (`@SchedulerLock`, as `RetentionJob`), `JobPublisher.publishAfterCommit`.
- **Produces:**
  - `GenerationJob` (common): `public record GenerationJob(String runId, int attempt, boolean skipIfUnchanged)`, plus a constructor `GenerationJob(String runId, int attempt)` that sets `skipIfUnchanged = false`, so existing callers and in-flight messages keep working. JSON field name `skipIfUnchanged`.
  - `JobPublisher.publishAfterCommit(String runId, boolean skipIfUnchanged)`. The existing `publishAfterCommit(String runId)` delegates with `false`.
  - `RunService.createScheduled(SpecSource source, String createdBy, boolean skipIfUnchanged)` returns the new `GenerationRun`. It is `@Transactional`, creates a run with `trigger = SCHEDULE`, `dryRun = false`, `triggeredByUserId = createdBy`, `parentRunId = null`, and publishes the job with the flag after commit.
  - `RunScheduleRepository.claimDue(Instant now, int limit)`: `List<RunSchedule>` via `@Query(nativeQuery = true)`:
    ```sql
    SELECT * FROM run_schedules
     WHERE enabled AND next_fire_at <= :now
     ORDER BY next_fire_at
     LIMIT :limit
     FOR UPDATE SKIP LOCKED
    ```
    Must run inside a transaction.
  - Schedule job: `ScheduleRunner.tick()`, `@Scheduled(fixedDelay = 30_000)` and `@SchedulerLock(name = "schedules", lockAtMostFor = "PT5M")`. Batch size 50.
  - Per row, in one transaction: a run is created with `createScheduled`, `last_fired_at = now`, and `next_fire_at = CronSchedule.nextFires(cron, zone, now, 1).getFirst()`. Missed fires collapse into the one run: the next fire is computed from `now`, never from the old `next_fire_at`.
  - Org gate: when `FeatureFlags.isEnabled(SCHEDULES, project.getOrgId())` is false, the row is left untouched (no run, no `next_fire_at` change). The row stays due and is picked up again once the flag turns on.
  - A row whose source or project no longer exists (deleted, or hidden by `@SQLRestriction`) is set to `enabled = false` and logged at WARN.

## Tasks

### Task 1: Job message carries skipIfUnchanged
- [ ] **Step 1: Write the failing test**

```java
@Test void legacyConstructor_defaultsSkipIfUnchangedToFalse() {
  assertThat(new GenerationJob("01RUN", 1).skipIfUnchanged()).isFalse();
}
@Test void jsonRoundTrip_keepsSkipIfUnchanged() {
  // JsonMapper: write GenerationJob("01RUN", 1, true) -> read back -> skipIfUnchanged true
}
@Test void jsonWithoutField_readsAsFalse() {
  // {"runId":"01RUN","attempt":1} -> skipIfUnchanged false
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :common:test --tests '*GenerationJobTest'`

- [ ] **Step 3: Implement** the record change and the secondary constructor (a canonical record with an extra constructor that calls `this(runId, attempt, false)`). Add `publishAfterCommit(String runId, boolean skipIfUnchanged)` in `JobPublisher`; change `publishAfterCommit(String runId)` to delegate.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :common:test --tests '*GenerationJobTest' :api-app:test --tests '*JobPublisher*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(common): job message carries skipIfUnchanged"`

### Task 2: Claim query and createScheduled
- [ ] **Step 1: Write the failing test** (`SCH02SchedulerIT`, first half)

```java
@Test void claimDue_returnsOnlyEnabledRowsWhoseNextFireIsNotLater() {
  // rows: enabled due, enabled future, disabled due -> claimDue(now, 50) == [enabled due]
}
@Test void concurrentClaim_skipsRowsLockedByAnotherTransaction() {
  // tx A claims the row and holds it open; tx B claimDue(now, 50) returns empty (SKIP LOCKED)
}
@Test void createScheduled_setsTriggerScheduleAndDryRunFalse() {
  // run.getTrigger() == SCHEDULE, isDryRun() false, triggeredByUserId == createdBy
}
@Test void createScheduled_publishesJobWithFlag_afterCommit() {
  // captured JobPublisher call: runId, skipIfUnchanged == schedule value
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SCH02SchedulerIT'`

- [ ] **Step 3: Implement**: add `claimDue` to `RunScheduleRepository`. In `RunService`, move the body of `create(...)` into a private `newRun(projectId, trigger, dryRun, userId, parentRunId, specSource)` and add `createScheduled`, which calls `newRun` and `jobs.publishAfterCommit(run.getId(), skipIfUnchanged)`. Keep `create`'s behaviour identical so v1 is untouched.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SCH02SchedulerIT' --tests '*RunServiceTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): claim due schedules and create scheduled runs"`

### Task 3: ScheduleRunner job and ScheduleFiring
- [ ] **Step 1: Write the failing test** (`SCH02SchedulerIT`, second half; the clock is a mutable `InstantSource` bean in a `@TestConfiguration`)

```java
@Test void dueSchedule_firesOneScheduleRun() {
  // next_fire_at = 10:00, clock = 10:00:30 -> one run trigger SCHEDULE; last_fired_at = 10:00:30
  // next_fire_at = 11:00 for an hourly cron
}
@Test void missedFires_collapseIntoOneRun() {
  // hourly, next_fire_at = 07:00, clock = 10:00:10 -> exactly one run; next_fire_at = 11:00
}
@Test void notDue_notFired() { }
@Test void disabledSchedule_notFired() { }
@Test void flagOff_forOrg_rowUntouched() {
  // SCHEDULES off for the org -> no run, next_fire_at unchanged
}
@Test void jobMessage_carriesSkipIfUnchanged() {
  // schedule skip_if_unchanged = true -> published GenerationJob.skipIfUnchanged() true
}
@Test void sourceDeleted_disablesRow() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SCH02SchedulerIT'`

- [ ] **Step 3: Implement**
  - `ScheduleFiring` (`@Component`): `fireDue(int limit)` runs `TransactionTemplate.execute` around the claim, then for each row calls `fire(row, now)`. `fire` loads the source (`SpecSourceRepository.findById`) and the project (`ProjectRepository.findById`). Missing: set `enabled = false`, WARN log, continue. Flag off for `project.getOrgId()`: continue without touching the row. Otherwise `runs.createScheduled(source, row.getCreatedBy(), row.isSkipIfUnchanged())`, then set `lastFiredAt`, `nextFireAt` from `CronSchedule`. `zone` comes from `row.getTimezone()`.
  - `ScheduleRunner` (`@Component`): `@Scheduled(fixedDelay = 30_000)` and `@SchedulerLock(name = "schedules", lockAtMostFor = "PT5M")` on `tick()`, which calls `firing.fireDue(50)`. Nothing else in the class. Put the lock config in the same style as `RetentionJob`.
  - Clock: `InstantSource` bean from SCH-01's `ScheduleConfig`. Tests replace it.
- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SCH02SchedulerIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): fire due schedules from a ShedLock job every 30 s"`

---

## Done when

- [ ] All tasks above are committed on `ticket/sch-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SCHEDULES` and on when the flag is on (the job does nothing for orgs where the flag is off).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
