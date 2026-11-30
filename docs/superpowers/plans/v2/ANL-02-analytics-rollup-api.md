# ANL-02 · Analytics rollup + API

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Aggregate runs per project and day into a `run_daily_stats` rollup, computed nightly and idempotently, and serve `GET /api/v1/orgs/{orgId}/analytics` with a live figure for today.

**Lane:** API · **Depends on:** [ANL-01](ANL-01-run-step-timing.md), [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~800 changed lines (hard limit 1000) · **Branch:** `ticket/anl-02`

**Spec:** v2 §8 Run analytics (73), v2 §9 (`GET /orgs/{orgId}/analytics?projectId&from&to`, `ANALYTICS_VIEW`)

**Flag:** `ANALYTICS` · the endpoint returns 404 when the flag is off for the org.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V23__run_daily_stats.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/RunDailyStat.java` (entity)
- Create: `backend/domain/src/main/java/dev/emitkit/domain/RunDailyStatKey.java` (`@Embeddable`: `projectId`, `day`)
- Create: `backend/domain/src/main/java/dev/emitkit/domain/RunDailyStatRepository.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/analytics/DailyAggregate.java` (record)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/analytics/RunAggregator.java` (the four queries, shared by rollup and live)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/analytics/AnalyticsRollupService.java` (`rollupDay`, `rollupRange`, upsert)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/jobs/AnalyticsRollupJob.java` (nightly, ShedLock)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/analytics/AnalyticsBackfillRunner.java` (`emitkit.analytics.backfill.from` / `to`)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/analytics/AnalyticsService.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/analytics/AnalyticsController.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/analytics/AnalyticsResponse.java` (records: `AnalyticsResponse`, `AnalyticsDay`, `FailureCodeCount`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/access/Permission.java` (add `ANALYTICS_VIEW`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/access/RolePermissions.java` (grant `ANALYTICS_VIEW` to ADMIN, EDITOR, VIEWER)
- Modify: `frontend/openapi.json`, `frontend/src/lib/api/generated/**` (contract regeneration)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/ANL02RunDailyStatsIT.java` (extends `PostgresIT`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/analytics/RunAggregatorIT.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/analytics/AnalyticsControllerIT.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/jobs/AnalyticsRollupJobIT.java`

## Interfaces

- **Consumes:**
  - From ANL-01: table `generation_run_steps` (columns `run_id`, `step`, `status`, `started_at`, `finished_at`); entity `GenerationRunStep`.
  - From V3 and later: `generation_runs` (`id`, `project_id`, `status`, `dry_run`, `change_type`, `failure_code`, `started_at`, `finished_at`, `created_at`); `projects.org_id`; `RunStatus`, `ChangeType`, `StepName`.
  - From FLAG-01: `@RequiresFlag(FeatureFlag.ANALYTICS)`, `FeatureFlags`.
  - From v1: `OrgAccessService.require(orgId, Permission)`, `ProjectRepository` (to check a `projectId` belongs to the org), `AppException`, `ErrorCode`.
  - From v1: `RetentionJob` shows the ShedLock and cron pattern (`@Scheduled(cron = ..., zone = "UTC")` with `@SchedulerLock(name, lockAtMostFor = "PT30M")`).
- **Produces:**
  - Table `run_daily_stats` (V23):
    ```
    org_id             varchar(26)  NOT NULL REFERENCES organizations (id)
    project_id         varchar(26)  NOT NULL REFERENCES projects (id)
    day                date         NOT NULL                      -- UTC day
    status_counts      jsonb        NOT NULL DEFAULT '{}'         -- {"SUCCESS": 4, "FAILED": 1, ...}
    p50_ms             bigint                                     -- null when no finished runs
    p95_ms             bigint
    step_p95           jsonb        NOT NULL DEFAULT '{}'         -- {"FETCH_SPEC": 1200, ...} ms
    breaking_count     int          NOT NULL DEFAULT 0
    versions_released  int          NOT NULL DEFAULT 0
    computed_at        timestamptz  NOT NULL
    PRIMARY KEY (project_id, day)
    INDEX run_daily_stats_org_day_idx (org_id, day)
    ```
  - **Definitions (used by the rollup, the live figure and the API, so they match):**
    - Only **non-dry runs** count (`dry_run = false`), created in the day `[day 00:00 UTC, next day 00:00 UTC)` by `created_at`.
    - `status_counts`: count per `RunStatus` name.
    - Duration of a run: `finished_at - started_at` in ms, over runs with both set. `p50_ms` / `p95_ms` are `percentile_cont` over those durations, rounded to bigint.
    - `step_p95`: `percentile_cont(0.95)` over `generation_run_steps` durations in ms, grouped by step, for the same runs. Steps with no finished rows are omitted.
    - `breaking_count`: runs with `change_type = 'MAJOR'`, any status.
    - `versions_released`: runs with `status = 'SUCCESS'`.
  - `RunDailyStatRepository extends JpaRepository<RunDailyStat, RunDailyStatKey>`, with `List<RunDailyStat> findByKeyProjectIdInAndKeyDayBetween(Collection<String>, LocalDate, LocalDate)`.
  - `AnalyticsRollupService.rollupDay(LocalDate day)` and `rollupRange(LocalDate from, LocalDate to)` (inclusive). Idempotent: each row is written with `INSERT ... ON CONFLICT (project_id, day) DO UPDATE` and `computed_at = now`. A second run writes the same values.
  - Nightly job `AnalyticsRollupJob`: `@Scheduled(cron = "0 15 0 * * *", zone = "UTC")` and `@SchedulerLock(name = "analytics-rollup", lockAtMostFor = "PT30M")`. It rolls up **yesterday** (UTC) only.
  - Backfill: `AnalyticsBackfillRunner` (`ApplicationRunner`, `@ConditionalOnProperty("emitkit.analytics.backfill.from")`) reads `emitkit.analytics.backfill.from` and `emitkit.analytics.backfill.to` (ISO dates, inclusive) and calls `rollupRange`. Remove the property after the run.
  - `Permission.ANALYTICS_VIEW`, granted to ADMIN, EDITOR and VIEWER.
  - `GET /api/v1/orgs/{orgId}/analytics?projectId={pid}&from={YYYY-MM-DD}&to={YYYY-MM-DD}`. Permission `ANALYTICS_VIEW`. `projectId` is optional and must belong to `orgId`, else `404 NOT_FOUND`. `from` and `to` are required, `from <= to`, and at most 366 days apart. Otherwise `400 VALIDATION_FAILED`. `200`:
    ```json
    {
      "from": "2026-11-01", "to": "2026-11-30", "projectId": null,
      "days": [
        {"day": "2026-11-01", "runs": 5, "statusCounts": {"SUCCESS": 4, "FAILED": 1},
         "successRate": 0.8, "p50Ms": 42000, "p95Ms": 130000,
         "stepP95Ms": {"FETCH_SPEC": 1200, "RUN_GENERATORS": 90000},
         "breakingCount": 0, "versionsReleased": 4}
      ],
      "topFailureCodes": [{"code": "CHECK_FAILED", "count": 3}]
    }
    ```
    - `days` has **one entry per day in the range, zero-filled**, so charts never have gaps. A day with no runs has `runs: 0`, `successRate: null`, `p50Ms`/`p95Ms: null`, `statusCounts: {}`, `stepP95Ms: {}`.
    - `successRate` = `SUCCESS` / (`SUCCESS` + `FAILED` + `CANCELLED`), or `null` when the denominator is 0.
    - `topFailureCodes`: up to 10 values of `generation_runs.failure_code` among `FAILED` non-dry runs in the range, highest count first. Computed live.
    - Days **before today (UTC)** come from `run_daily_stats`. **Today** is computed live with the same `RunAggregator` query as the rollup. With `projectId` absent, counts are summed across the org's projects from the rollup for past days, and p50, p95 and step p95 are computed live across the org's runs for the whole range (percentiles cannot be merged from per-project rows).

## Tasks

### Task 1: Migration, entity and rollup SQL

- [ ] **Step 1: Write the failing test**

```java
// ANL02RunDailyStatsIT (domain, extends PostgresIT)
@Test void rollupUpsertIsIdempotent() {
  // runs: 2 SUCCESS, 1 FAILED on 2026-11-27 (UTC) for project P
  rollup.rollupDay(LocalDate.of(2026, 11, 27));
  rollup.rollupDay(LocalDate.of(2026, 11, 27));
  assertThat(stats.count()).isEqualTo(1);
  assertThat(stats.findById(key(P, "2026-11-27"))).get().extracting(RunDailyStat::getStatusCounts)
      .isEqualTo(Map.of("SUCCESS", 2, "FAILED", 1));
}
@Test void dryRunsAndOtherDaysAreExcluded() {
  // one dry run SUCCESS on the day, one SUCCESS on the day before -> counts SUCCESS 0 on the day... only real runs of that day count
}
@Test void durationPercentilesFromFinishedRuns() {
  // finished durations 10s, 20s, 30s, 40s, 100s -> p50_ms 30000, p95_ms 88000 (percentile_cont 0.95 of 5 values = 40s + 0.8*(100-40)s = 88s)
}
@Test void stepP95_groupedByStep() {
  // two FETCH_SPEC rows 1000 ms and 3000 ms -> step_p95 FETCH_SPEC 2900 (0.95 of [1000,3000] = 1000 + 0.95*2000 = 2900)
}
@Test void breakingCountAndVersionsReleased() {
  // one MAJOR FAILED run, one SUCCESS run -> breaking_count 1, versions_released 1
}
@Test void dayBoundaryIsUtc() {
  // run created 2026-11-27T23:59:59Z counts for 27, 2026-11-28T00:00:00Z counts for 28
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run (from `backend/`): `./gradlew :domain:test --tests 'dev.emitkit.domain.ANL02RunDailyStatsIT'`

- [ ] **Step 3: Implement**

  - `V23__run_daily_stats.sql` as in **Produces**.
  - `RunDailyStatKey` (`@Embeddable`, `projectId` as `project_id`, `day` as `LocalDate`, `equals`/`hashCode`), `RunDailyStat` (`@Entity`, `@EmbeddedId`, `orgId`, `@JdbcTypeCode(SqlTypes.JSON) Map<String, Integer> statusCounts`, `Long p50Ms`, `Long p95Ms`, `@JdbcTypeCode(SqlTypes.JSON) Map<String, Long> stepP95`, `int breakingCount`, `int versionsReleased`, `Instant computedAt`).
  - `RunAggregator` (`@Component`, `JdbcClient`). `List<DailyAggregate> aggregate(@Nullable String orgId, @Nullable String projectId, Instant from, Instant to, boolean byProject)`. Runs the queries below, scoped by `projectId` when set, else by `orgId`. `byProject = false` sets `project_id` to `null` in the output and groups by day only. Fields of `DailyAggregate`: `projectId`, `day`, `statusCounts`, `p50Ms`, `p95Ms`, `stepP95`, `breakingCount`, `versionsReleased`.
    - Day expression: `(r.created_at AT TIME ZONE 'UTC')::date`.
    - Status counts: `select project_id, day, status, count(*) from generation_runs r where dry_run = false and created_at >= :from and created_at < :to [scope] group by 1, 2, 3`.
    - Durations: take `extract(epoch from (finished_at - started_at)) * 1000` as `d` for runs with both timestamps set, then `percentile_cont(0.5) within group (order by d)` and `percentile_cont(0.95) within group (order by d)`, grouped by project and day.
    - Step p95: join `generation_run_steps s` to `generation_runs r` on `r.id = s.run_id`, with `s.finished_at is not null`, `percentile_cont(0.95)` of the step duration in ms, grouped by project, day and `s.step`.
    - Breaking and released: `count(*) filter (where change_type = 'MAJOR')` and `count(*) filter (where status = 'SUCCESS')`, with the same `dry_run = false` filter as the other queries.
  - `AnalyticsRollupService`: `rollupDay(day)` calls `rollupRange(day, day)`. `rollupRange(from, to)` converts to `[from 00:00Z, to+1 00:00Z)`, aggregates with `byProject = true`, and upserts each row through a native `INSERT ... ON CONFLICT (project_id, day) DO UPDATE SET ...`. `org_id` comes from `projects.org_id` (join on the aggregate's project). Write JSON with `ObjectMapper`.

- [ ] **Step 4: Run it — expect PASS**

Run: `./gradlew :domain:test --tests 'dev.emitkit.domain.ANL02RunDailyStatsIT' :api-app:test --tests 'dev.emitkit.api.analytics.RunAggregatorIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): run_daily_stats rollup SQL and upsert"`

### Task 2: Nightly job and backfill

- [ ] **Step 1: Write the failing test**

```java
// AnalyticsRollupJobIT
@Test void nightlyRollsUpYesterdayOnly() {
  clock fixed at 2026-11-28T00:15:00Z
  job.run();
  // stats rows exist for 2026-11-27 and none for 2026-11-28
}
@Test void lockPreventsSecondConcurrentRun() { }   // ShedLock: second call while locked is a no-op
@Test void backfillRange_fillsEveryDayInclusive() {
  // emitkit.analytics.backfill.from=2026-11-20, to=2026-11-22 -> 3 days of rows where runs exist
}
@Test void backfillRunnerIsInactiveWithoutProperty() { }
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.jobs.AnalyticsRollupJobIT'`

- [ ] **Step 3: Implement**

  - `AnalyticsRollupJob` (`@Component`, takes `AnalyticsRollupService` and an `InstantSource`): `@Scheduled(cron = "0 15 0 * * *", zone = "UTC")` and `@SchedulerLock(name = "analytics-rollup", lockAtMostFor = "PT30M")` on `run()`, which calls `rollupDay(LocalDate.now(clock, UTC).minusDays(1))` and logs the row count.
  - `AnalyticsBackfillRunner`: `@Component @ConditionalOnProperty(prefix = "emitkit.analytics.backfill", name = "from")`, `ApplicationRunner`, reads `from` and `to` with `@Value`, calls `rollupRange`.

- [ ] **Step 4: Run it — expect PASS**

Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.jobs.AnalyticsRollupJobIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): nightly analytics rollup and backfill runner"`

### Task 3: Analytics endpoint

- [ ] **Step 1: Write the failing test**

```java
// AnalyticsControllerIT
@Test void returnsZeroFilledDaysForTheRange() throws Exception {
  // GET ?from=2026-11-01&to=2026-11-03 with no runs -> days.length 3, each runs 0, successRate null
}
@Test void pastDaysComeFromRollupAndTodayIsLive() throws Exception {
  // rollup row for 2026-11-27 with SUCCESS 2; today (fixed clock 2026-11-28) has one live SUCCESS run
  // GET ?from=2026-11-27&to=2026-11-28 -> day 27 runs 2, day 28 runs 1
}
@Test void successRateExcludesDryRunsAndOtherTerminalStates() throws Exception {
  // SUCCESS 3, FAILED 1, CANCELLED 1, QUEUED 5 -> successRate 0.6
}
@Test void topFailureCodesCountedAndSorted() throws Exception {
  // failure codes CHECK_FAILED x3, GENERATOR_ERROR x1 -> first is CHECK_FAILED count 3
}
@Test void projectOutsideOrg_returns404() throws Exception { }
@Test void rangeTooLong_returns400() throws Exception { }        // 367 days -> 400 VALIDATION_FAILED
@Test void fromAfterTo_returns400() throws Exception { }
@Test void viewerRole_canRead() throws Exception { }             // VIEWER has ANALYTICS_VIEW
@Test void nonMember_returns404() throws Exception { }           // OrgAccessService.require semantics
@Test void flagOff_returns404() throws Exception { }            // ANALYTICS off
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.analytics.AnalyticsControllerIT'`

- [ ] **Step 3: Implement**

  - `Permission`: add `ANALYTICS_VIEW`. `RolePermissions`: add it to ADMIN (automatic through `values()`), EDITOR and VIEWER sets.
  - `AnalyticsController`: `@RestController`, `@RequestMapping("/api/v1/orgs/{orgId}/analytics")`, `@RequiresFlag(FeatureFlag.ANALYTICS)`, `@GetMapping`. Params `projectId` (optional), `from`, `to` (`LocalDate`, `@RequestParam(required = true)`). Calls `orgAccess.require(orgId, Permission.ANALYTICS_VIEW)`, then `AnalyticsService.report(orgId, projectId, from, to)`.
  - `AnalyticsService.report`: validate the range. Check `projectId` with `ProjectRepository` (`org_id` must equal `orgId`). Read stored rows for days before today (UTC) with `RunDailyStatRepository`. Compute today live with `RunAggregator` (`byProject` as needed, see **Produces** for the org-wide rule). Build the zero-filled `days` list. Compute `topFailureCodes` with one live query.
  - `AnalyticsResponse` and `AnalyticsDay` records follow the JSON in **Produces**. Use `@Schema(requiredMode = REQUIRED)` as in `RunDetail`.
  - Contract: run `scripts/export-openapi.sh` and `pnpm gen:api` in the same PR.

- [ ] **Step 4: Run it — expect PASS**

Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.analytics.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): GET /orgs/{orgId}/analytics behind ANALYTICS"`

---

## Done when

- [ ] All tasks above are committed on `ticket/anl-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] Re-running the rollup for a day writes the same rows (idempotent).
- [ ] The endpoint returns 404 with `ANALYTICS` off and for non-members, and 200 with zero-filled days otherwise.
- [ ] PR description lists what this ticket **Produces** so ANL-04 can start (the response JSON, `Permission.ANALYTICS_VIEW`, the `run_daily_stats` table, the definitions above).
