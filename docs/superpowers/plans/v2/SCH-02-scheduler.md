# SCH-02 · Scheduler: fire due schedules

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an api-app job, under ShedLock, that runs every 30 s, claims due `run_schedules` rows and creates one `SCHEDULE` run per due row, passing `skipIfUnchanged` in the job message.

**Lane:** API · **Depends on:** [SCH-01](SCH-01-schedules-api.md), [SRC-03](SRC-03-scope-endpoints-by-source.md), [RUN-06](RUN-06-run-model-v2.md) · **Size budget:** ~500 changed lines (hard limit 1000) · **Branch:** `ticket/sch-02`

**Spec:** v2 §5.1 · **Flag:** `SCHEDULES` (checked per org inside the job with `FeatureFlags.isEnabled`; no route, so no `@RequiresFlag`)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/api-app/src/main/java/dev/emitkit/api/schedules/ScheduleRunner.java` (the `@Scheduled` + `@SchedulerLock` job)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/schedules/ScheduleFiring.java` (claims and fires one row per transaction)
- Modify: `backend/common/src/main/java/dev/emitkit/common/messaging/GenerationJob.java` (adds only the `withAttempt` method; the `skipIfUnchanged` component belongs to SRC-07, see Interfaces)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/messaging/RetryRouter.java` (retry copies the job with `job.withAttempt(next)`, so the flag survives a retry)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/JobPublisher.java` (overload with the flag)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunService.java` (one `create` overload with the flag)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/RunScheduleRepository.java` (claim query)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/schedules/SCH02SchedulerIT.java` (`@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})`)
- Test: `backend/common/src/test/java/dev/emitkit/common/messaging/GenerationJobTest.java`
- Test: extend `backend/api-app/src/test/java/dev/emitkit/api/runs/JobPublisherTest.java` and `backend/worker-app/src/test/java/dev/emitkit/worker/messaging/WRK11RetryCancelIT.java` (the existing `RetryRouter` coverage) with one case each

## Interfaces
- **Consumes:**
  - From SCH-01: entity `RunSchedule` (`getSpecSourceId`, `getCron` (6 fields), `getTimezone`, `isEnabled`, `isSkipIfUnchanged`, `getCreatedBy`, setters for `enabled`, `lastFiredAt`, `nextFireAt`) and `RunScheduleRepository`; `CronSchedule.zone(String)` and `CronSchedule.nextFires(cron6, zone, after, count)`; the `java.time.Clock` bean.
  - From SRC-03: `RunService.create(SpecSource source, RunTrigger trigger, boolean dryRun, @Nullable String userId, @Nullable String parentRunId)`; `GenerationJob(String runId, int attempt, @Nullable String specSourceId)` with a 2-argument constructor; `JobPublisher.publishAfterCommit(String runId, @Nullable String specSourceId)`; `SpecSourceRepository.findById`.
  - From [SRC-07](SRC-07-spec-from-url-pipeline.md): the `skipIfUnchanged` component on `GenerationJob` and the worker's no-change short-circuit that reads it. **SRC-07 owns the field; this ticket only sets it.** The final record shape (SRC-03's `specSourceId` plus SRC-07's flag) is below.
  - From RUN-06: `RunTrigger.SCHEDULE`.
  - From FLAG-01: `FeatureFlags.isEnabled(FeatureFlag.SCHEDULES, orgId)`.
  - Existing: ShedLock (`@SchedulerLock`, as `jobs/RetentionJob`), `ProjectRepository.findById` (soft-deleted projects are hidden by `@SQLRestriction`).
- **Produces:**
  - `GenerationJob` (common). SRC-03 and SRC-07 together give the record four components. This ticket relies on exactly this shape and adds only `withAttempt`:
    ```java
    public record GenerationJob(String runId, int attempt, @Nullable String specSourceId, boolean skipIfUnchanged) {
      // 2-argument and 3-argument constructors from SRC-03 / SRC-07 stay; both set skipIfUnchanged = false
      public GenerationJob withAttempt(int next) { return new GenerationJob(runId, next, specSourceId, skipIfUnchanged); }  // added here
    }
    ```
    JSON field `skipIfUnchanged`; a message without it (v1, in flight) reads as `false`.
  - `RetryRouter.retry` publishes `job.withAttempt(next)` instead of `new GenerationJob(runId, next)`. Without this, a retry would drop `specSourceId` and `skipIfUnchanged` (today it rebuilds the job from `runId` and the attempt only).
  - `JobPublisher.publishAfterCommit(String runId, @Nullable String specSourceId, boolean skipIfUnchanged)`; the 2-argument form delegates with `false`.
  - `RunService.create(SpecSource source, RunTrigger trigger, boolean dryRun, @Nullable String userId, @Nullable String parentRunId, boolean skipIfUnchanged)`; SRC-03's 5-argument `create` delegates with `false`. No other change to `RunService` (PRV-01 and SRC-05 also touch it; keep the diff small).
  - `RunScheduleRepository.claimNextDue(Instant now)`: `Optional<RunSchedule>`, `@Query(nativeQuery = true)`, called inside a transaction:
    ```sql
    SELECT * FROM run_schedules
     WHERE enabled AND next_fire_at <= :now
     ORDER BY next_fire_at, id
     LIMIT 1
     FOR UPDATE SKIP LOCKED
    ```
  - `ScheduleRunner.tick()`: `@Scheduled(fixedDelay = 30_000)`, `@SchedulerLock(name = "schedules", lockAtMostFor = "PT5M", lockAtLeastFor = "PT20S")`; calls `ScheduleFiring.fireDue(50)`.
  - `ScheduleFiring.fireDue(int limit)`: `now = clock.instant()` once per tick; up to `limit` times, in a **new transaction per row** (`TransactionTemplate`): claim one row; none → stop. Then:

    | Row state | Action |
    |---|---|
    | project missing or soft-deleted | `enabled = false`, WARN log with schedule id; no run |
    | `SCHEDULES` off for `project.getOrgId()` | no run; `next_fire_at = nextFires(cron, zone, now, 1)[0]`; `last_fired_at` unchanged |
    | otherwise | `runService.create(source, SCHEDULE, false, row.getCreatedBy(), null, row.isSkipIfUnchanged())`; `last_fired_at = now`; `next_fire_at = nextFires(cron, zone, now, 1)[0]` |

    - The next fire is computed from `now`, never from the old `next_fire_at`, so missed fires collapse into one run.
    - A flag-off row is moved forward rather than left due: a left-due row would sort first every tick and, with 50 of them, starve every other org's schedules.
    - The run and the row update commit together; the job is published after commit (`JobPublisher`), so a crash never leaves a run without a moved schedule or vice versa.
    - If a row throws (for example the source was deleted between claim and create), roll that transaction back, log ERROR with the schedule id, and in a separate transaction set its `next_fire_at` from `now` so it does not block the queue. Continue with the next row.
    - Deleting a spec source deletes its schedule (SCH-01's `ON DELETE CASCADE`).

## Tasks

### Task 1: Job message carries skipIfUnchanged through publish and retry (SRC-07 has added the component)
- [ ] **Step 1: Write the failing test**

```java
// GenerationJobTest
@Test void withAttempt_keepsSourceAndSkip() {
  assertThat(new GenerationJob("01RUN", 0, "src", true).withAttempt(2)).isEqualTo(new GenerationJob("01RUN", 2, "src", true));
}
// JobPublisherTest
@Test void publishAfterCommit_withSkip_sendsSkipTrue() { }
// WRK11RetryCancelIT
@Test void retry_keepsSkipIfUnchanged() { }             // a transient failure on a skip=true job -> retry message has skip=true, attempt+1
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :common:test --tests 'GenerationJobTest' :api-app:test --tests 'JobPublisherTest' :worker-app:test --tests 'WRK11RetryCancelIT'`

- [ ] **Step 3: Implement** `withAttempt` on the record, the `JobPublisher` overload, and the `RetryRouter` change. Do not touch the record's components: SRC-07 owns them.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit**: `git commit -m "feat(common): job message carries skipIfUnchanged through retries"`

### Task 2: Claim query and the create overload
- [ ] **Step 1: Write the failing test** (`SCH02SchedulerIT`, first half)

```java
@Test void claimNextDue_returnsOnlyEnabledRowsWhoseNextFireIsNotLater() {
  // rows: enabled due (09:00), enabled future (11:00), disabled due (08:00); now 10:00 -> enabled due
}
@Test void claimNextDue_skipsRowLockedByAnotherTransaction() {
  // tx A claims the only due row and holds it open; tx B claimNextDue(now) is empty
}
@Test void createWithSkip_setsTriggerScheduleDryRunFalseUserAndSource() {
  // run.getTrigger() == SCHEDULE, isDryRun() false, triggeredByUserId == createdBy, specSourceId == source id
}
@Test void createWithSkip_publishesJobAfterCommit_withFlag() { }   // queue receives GenerationJob(runId, 0, sourceId, true)
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'SCH02SchedulerIT'`

- [ ] **Step 3: Implement** `claimNextDue` and the `RunService.create` overload from **Produces** (the 5-argument form calls it with `false`; behaviour of v1 callers is unchanged).

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'SCH02SchedulerIT' --tests 'RUN01RunsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): claim due schedules and create scheduled runs"`

### Task 3: ScheduleRunner job and ScheduleFiring
- [ ] **Step 1: Write the failing test** (`SCH02SchedulerIT`, second half; a `@TestConfiguration` provides a mutable `Clock` marked `@Primary`; tests call `ScheduleFiring.fireDue(50)` directly)

```java
@Test void dueSchedule_firesOneScheduleRun() {
  // hourly "0 0 * * * *" UTC, next_fire_at 10:00, clock 10:00:30 -> one SCHEDULE run;
  // last_fired_at 10:00:30; next_fire_at 11:00
}
@Test void missedFires_collapseIntoOneRun() {
  // hourly, next_fire_at 07:00, clock 10:00:10 -> exactly one run; next_fire_at 11:00
}
@Test void secondTickSameMinute_noSecondRun() { }      // fireDue twice at 10:00:30 -> still one run
@Test void timezone_dailyNineBerlin_nextFireIs0800Utc() {
  // "0 0 9 * * *" Europe/Berlin, fired at 2026-11-29T08:00:05Z -> next_fire_at 2026-11-30T08:00:00Z
}
@Test void notDue_notFired() { }
@Test void disabledSchedule_notFired() { }
@Test void flagOffForOrg_noRun_nextFireMovedForward() {
  // SCHEDULES off for the org, next_fire_at 09:00, clock 10:00 -> no run; next_fire_at 11:00; last_fired_at null
}
@Test void flagOffRows_doNotStarveOtherOrgs() {
  // 60 due rows in a flag-off org (older next_fire_at) + 1 due row in a flag-on org -> after two ticks the flag-on row has fired
}
@Test void flagAllowlistedOrg_fires() { }
@Test void softDeletedProject_disablesRow() { }
@Test void failingRow_isMovedForward_otherRowsStillFire() { }
@Test void jobMessage_carriesSkipIfUnchanged() { }     // skip_if_unchanged true -> published job skipIfUnchanged true
@Test void runnerTick_hasSchedulerLock() { }           // reflection: @SchedulerLock(name = "schedules") on ScheduleRunner.tick
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'SCH02SchedulerIT'`

- [ ] **Step 3: Implement**
  - `ScheduleFiring` (`@Component`), constructor-injected: `RunScheduleRepository`, `SpecSourceRepository`, `ProjectRepository`, `RunService`, `FeatureFlags`, `PlatformTransactionManager` (build a `TransactionTemplate`), `Clock`. Logic as the table in **Produces**. `zone` = `CronSchedule.zone(row.getTimezone())`.
  - `ScheduleRunner` (`@Component`): only `tick()` with the annotations in **Produces**, in the style of `RetentionJob`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'SCH02SchedulerIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): fire due schedules from a ShedLock job every 30 s"`

---

## Done when

- [ ] All tasks above are committed on `ticket/sch-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SCHEDULES`: the job creates no run for an org where the flag is off, and fires when it is on (globally or allowlisted).
- [ ] PR description lists what this ticket **Produces** (`GenerationJob.withAttempt`, the `JobPublisher` and `create` overloads) so dependent tickets can start.
