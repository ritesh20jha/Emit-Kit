# ANL-01 · Per-step timing table

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Record when each pipeline step of a run starts and ends in a new `generation_run_steps` table, and use it for step durations in run detail, with the v1 log-span timing kept as the fallback for runs that have no rows.

**Lane:** WRK · **Depends on:** — · **Size budget:** ~400 changed lines (hard limit 1000) · **Branch:** `ticket/anl-01`

**Spec:** v2 §8 Run analytics (`generation_run_steps`), v2 §5.0

**Flag:** none. The table is internal data with no user-visible change. Run detail only reads it for runs that have rows, so v1 runs look the same.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V22__generation_run_steps.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunStep.java` (entity)
- Create: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunStepKey.java` (`@Embeddable` id: `runId`, `step`)
- Create: `backend/domain/src/main/java/dev/emitkit/domain/StepRunStatus.java` (enum)
- Create: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunStepRepository.java`
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/StepTimings.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/PipelineRunner.java` (write timings; new `StepTimings` constructor parameter in both constructors)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunMapper.java` (durations from the table, log span as fallback)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/ANL01StepTimingIT.java` (extends `PostgresIT`)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/pipeline/ANL01StepTimingTest.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/runs/RunMapperStepsTest.java` (extend)

## Interfaces

- **Consumes:** `generation_runs(id)` (V3); `StepName` (domain, eleven values in pipeline order); `PipelineRunner`, `StepResult`, `CancelledException` (worker pipeline package); `RunMapper` and `StepState` (api runs package).
- **Produces:**
  - Table `generation_run_steps` (V22):
    ```
    run_id      varchar(26)  NOT NULL REFERENCES generation_runs (id)
    step        varchar(32)  NOT NULL CHECK (step IN ('FETCH_SPEC','PARSE_SPEC','LINT_SPEC','DIFF_SPEC','CALC_VERSION','BREAKING_GATE','RUN_GENERATORS','SYNTAX_CHECK','PACKAGE_ARTIFACT','COMMIT_OUTPUT','FINALIZE'))
    status      varchar(16)  NOT NULL CHECK (status IN ('RUNNING','SUCCESS','FAILED','SKIPPED','CANCELLED'))
    started_at  timestamptz  NOT NULL
    finished_at timestamptz
    PRIMARY KEY (run_id, step)
    ```
    Index: none beyond the primary key. ANL-02 reads by `run_id` and by `(run_id, step)`, both covered.
  - Java: `enum StepRunStatus { RUNNING, SUCCESS, FAILED, SKIPPED, CANCELLED }`
  - `GenerationRunStep` entity (`@Entity`, table `generation_run_steps`, `@EmbeddedId GenerationRunStepKey key`) with `getKey()`, `getStatus()`, `getStartedAt()`, `getFinishedAt()`. `StepName` and `StepRunStatus` are `@Enumerated(STRING)`.
  - `GenerationRunStepRepository extends JpaRepository<GenerationRunStep, GenerationRunStepKey>`:
    - `List<GenerationRunStep> findByKeyRunId(String runId)`
    - `int upsertStarted(String runId, String step, Instant at)`: inserts `RUNNING` with `started_at = at`, or on conflict sets `status = 'RUNNING'`, `started_at = at`, `finished_at = null`. A retried step gets its latest attempt.
    - `int finish(String runId, String step, String status, Instant at)`: sets `status` and `finished_at = at` on the row.
    - `int insertSkippedIfAbsent(String runId, String step, Instant at)`: inserts `SKIPPED` with `started_at = finished_at = at`, or does nothing when a row exists.
  - `StepTimings` (worker, `@Component`, all methods `@Transactional`): `started(String runId, StepName step, Instant at)`, `finished(String runId, StepName step, StepRunStatus status, Instant at)`, `skipped(String runId, StepName step, Instant at)`.
  - Run detail: `StepState.durationMs` is `finished_at - started_at` in ms when a row exists with `finished_at` set. A row still `RUNNING` gives `null`. With no rows, the v1 log span is used. The JSON shape of `RunDetail` is unchanged.

## Tasks

### Task 1: Migration V22 + entity + repository

- [ ] **Step 1: Write the failing test**

```java
@Test void stepRowKeyedByRunAndStep() {
  assertThat(steps.insertSkippedIfAbsent(run.getId(), "FETCH_SPEC", T0)).isEqualTo(1);
  assertThat(steps.insertSkippedIfAbsent(run.getId(), "FETCH_SPEC", T1)).isZero(); // ON CONFLICT DO NOTHING
}
@Test void stepCheckRejectsUnknownStepName() {
  assertThatThrownBy(() -> em.createNativeQuery(
          "insert into generation_run_steps (run_id, step, status, started_at)"
              + " values (:r, 'BOGUS', 'RUNNING', now())")
      .setParameter("r", run.getId()).executeUpdate())
      .isInstanceOf(PersistenceException.class);
}
@Test void upsertStarted_afterFinish_resetsTheRowForTheRetry() {
  steps.upsertStarted(run.getId(), "FETCH_SPEC", T1);
  steps.finish(run.getId(), "FETCH_SPEC", "FAILED", T2);
  steps.upsertStarted(run.getId(), "FETCH_SPEC", T3);
  GenerationRunStep row = steps.findByKeyRunId(run.getId()).get(0);
  assertThat(row.getStatus()).isEqualTo(StepRunStatus.RUNNING);
  assertThat(row.getStartedAt()).isEqualTo(T3);
  assertThat(row.getFinishedAt()).isNull();
}
@Test void finish_setsStatusAndFinishedAt() { /* upsertStarted(T1), finish(SUCCESS, T2) -> SUCCESS, finishedAt T2 */ }
```

Run the test with `T0 < T1 < T2 < T3` as fixed `Instant` values.

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :domain:test --tests 'dev.emitkit.domain.ANL01StepTimingIT'`

- [ ] **Step 3: Implement**

  - `V22__generation_run_steps.sql`: the table exactly as in **Produces**, with `CREATE TABLE`, the two CHECK constraints named `generation_run_steps_step_check` and `generation_run_steps_status_check` (same naming as V3), and a header comment that says it is an addition to v1 §4 (v2 §8).
  - `StepRunStatus`, `GenerationRunStepKey` (`@Embeddable`, fields `runId` (`@Column(name = "run_id")`) and `step` (`@Enumerated(STRING)`), public no-arg constructor for JPA, all-args constructor, `equals`/`hashCode`), `GenerationRunStep` (`@Entity`, `@Table(name = "generation_run_steps")`, `@EmbeddedId`, `status` as `@Enumerated(STRING)`, `@Column(name = "started_at", nullable = false)`, `@Column(name = "finished_at")`), following the style of `GenerationRunLog`.
  - `GenerationRunStepRepository` with the methods in **Produces**. The three writers are native queries with `@Modifying`:
    ```java
    @Modifying
    @Query(value = "insert into generation_run_steps (run_id, step, status, started_at)"
        + " values (:runId, :step, 'RUNNING', :at)"
        + " on conflict (run_id, step) do update set status = 'RUNNING',"
        + " started_at = excluded.started_at, finished_at = null", nativeQuery = true)
    int upsertStarted(@Param("runId") String runId, @Param("step") String step, @Param("at") Instant at);
    ```
    `finish` is `update generation_run_steps set status = :status, finished_at = :at where run_id = :runId and step = :step`. `insertSkippedIfAbsent` inserts `'SKIPPED'` with `started_at` and `finished_at` both set to `:at`, `on conflict (run_id, step) do nothing`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :domain:test --tests 'dev.emitkit.domain.ANL01StepTimingIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): V22 generation_run_steps table and repository"`

### Task 2: Write step timings from PipelineRunner

- [ ] **Step 1: Write the failing test**

```java
@Test void stepStartIsRecordedBeforeTheStepRuns() {
  // stub RUN_GENERATORS as a Continue step; run the pipeline on a QUEUED run
  InOrder order = inOrder(timings, steps);
  runner.run(runId);
  order.verify(timings).started(runId, StepName.FETCH_SPEC, T0);
  order.verify(steps).execute(any());
}
@Test void continueWritesSuccess() {
  runner.run(runId);
  verify(timings).finished(runId, StepName.FETCH_SPEC, StepRunStatus.SUCCESS, T0);
}
@Test void failWritesFailedAndStopsRows() {
  // BREAKING_GATE returns Fail
  runner.run(runId);
  verify(timings).finished(runId, StepName.BREAKING_GATE, StepRunStatus.FAILED, T0);
  verify(timings, never()).started(runId, StepName.RUN_GENERATORS, any());
}
@Test void parkLeavesTheRowRunning() {
  // BREAKING_GATE returns Park
  runner.run(runId);
  verify(timings, never()).finished(eq(runId), eq(StepName.BREAKING_GATE), any(), any());
}
@Test void resumedStepWithSavedOutputWritesSkipped() {
  // FETCH_SPEC already has a saved output on the run
  runner.run(runId);
  verify(timings).skipped(runId, StepName.FETCH_SPEC, T0);
  verify(timings, never()).started(runId, StepName.FETCH_SPEC, any());
}
@Test void cancelledStepWritesCancelled() {
  // the step throws CancelledException from checkCancelled inside execute
  assertThatThrownBy(() -> runner.run(runId)).isInstanceOf(CancelledException.class);
  verify(timings).finished(runId, StepName.RUN_GENERATORS, StepRunStatus.CANCELLED, T0);
}
@Test void transientExceptionLeavesRowRunning() {
  // a step throws TransientException
  assertThatThrownBy(() -> runner.run(runId)).isInstanceOf(TransientException.class);
  verify(timings, never()).finished(eq(runId), any(), any(), any());
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests 'dev.emitkit.worker.pipeline.ANL01StepTimingTest'`

- [ ] **Step 3: Implement**

  - `StepTimings` in `dev.emitkit.worker.pipeline`: a `@Component` with a constructor taking `GenerationRunStepRepository`. Its three methods call `upsertStarted`, `finish(..., status.name(), ...)`, and `insertSkippedIfAbsent`, with `step.name()` and `Instant`. Mark each method `@Transactional` (`org.springframework.transaction.annotation.Transactional`).
  - `PipelineRunner`: add a `StepTimings timings` parameter to both constructors (after `workDir`), store it, and update the existing test call sites to pass the new argument (`grep -rn 'new PipelineRunner(' backend/worker-app/src/test`).
  - In `run()`, inside the `for (StepName name : StepName.values())` loop:
    - On the resume skip branch (saved output present): call `timings.skipped(runId, name, clock.instant())`, then `continue`. The skip happens before `log.step`, so no `started` row is written.
    - Call `timings.started(runId, name, clock.instant())` right after `log.step(name)`, before the `current_step` update.
    - Wrap `execute(...)` in `try { ... } catch (CancelledException e) { timings.finished(runId, name, StepRunStatus.CANCELLED, clock.instant()); throw e; }`.
    - `StepResult.Continue`: after the existing `saveOutput` update succeeds, call `timings.finished(runId, name, SUCCESS, clock.instant())`.
    - `StepResult.Park`: no write. The row stays `RUNNING`, and the re-run after approval resets it with `started`.
    - `StepResult.Fail`: after `markFailed`, call `timings.finished(runId, name, FAILED, clock.instant())`.
    - `TransientException` propagates with no write.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests 'dev.emitkit.worker.pipeline.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): record per-step start and end in generation_run_steps"`

### Task 3: Run detail timings from the table

- [ ] **Step 1: Write the failing test**

```java
@Test void stepDurationComesFromTheStepTable() {
  // table row FETCH_SPEC: started T0, finished T0 + 4200 ms; log span says T0 .. T0 + 1000 ms
  when(steps.findByKeyRunId(run.getId())).thenReturn(List.of(row(FETCH_SPEC, T0, T0.plusMillis(4200))));
  assertThat(fetchSpec(steps(run))).extracting(StepState::durationMs).isEqualTo(4200L);
}
@Test void runningStepHasNullDuration() {
  // row with finished_at null
  assertThat(fetchSpec(steps(run))).extracting(StepState::durationMs).isNull();
}
@Test void noRows_fallsBackToLogSpan() {
  when(steps.findByKeyRunId(run.getId())).thenReturn(List.of());
  // logs.findStepSpans returns FETCH_SPEC span T0 .. T0 + 1000 ms
  assertThat(fetchSpec(steps(run))).extracting(StepState::durationMs).isEqualTo(1000L);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.runs.RunMapperStepsTest'`

- [ ] **Step 3: Implement**

  - `RunMapper` takes `GenerationRunStepRepository steps` in its constructor. In `steps(GenerationRun run)`, read `steps.findByKeyRunId(run.getId())` into a `Map<StepName, GenerationRunStep>` keyed by `getKey().getStep()`.
  - Per step: if a row exists, `durationMs = finishedAt == null ? null : Duration.between(startedAt, finishedAt).toMillis()`. If no row exists, keep the existing log-span calculation. Leave `stepStatus(...)` unchanged, so status logic is the same as v1.
  - Update the `RunMapper` construction in the existing test and in any Spring wiring. Spring injects it automatically.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests 'dev.emitkit.api.runs.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): take run step durations from generation_run_steps"`

---

## Done when

- [ ] All tasks above are committed on `ticket/anl-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] With the `RunDetail` JSON unchanged, v1 runs (no rows) show the same durations as before.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start (table `generation_run_steps`, `StepRunStatus`, `GenerationRunStepRepository` methods).
