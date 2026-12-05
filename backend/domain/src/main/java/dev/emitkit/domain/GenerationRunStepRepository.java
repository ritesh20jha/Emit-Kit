package dev.emitkit.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Step timings of generation runs, keyed by run and step. */
public interface GenerationRunStepRepository
    extends JpaRepository<GenerationRunStep, GenerationRunStepKey> {

  /**
   * The step rows of a run. Served by the primary key. A row can stay {@code RUNNING} after its run
   * has ended, so check the run's status before reading {@code RUNNING} as in progress.
   */
  List<GenerationRunStep> findByKeyRunId(String runId);

  /**
   * Marks a step as started. Inserts the row, or on conflict resets it to {@code RUNNING} with the
   * new start, so a retried step keeps only its latest attempt. Returns the count written.
   */
  @Transactional
  @Modifying
  @Query(
      value =
          "insert into generation_run_steps (run_id, step, status, started_at)"
              + " values (:runId, :step, 'RUNNING', :at)"
              + " on conflict (run_id, step) do update set status = 'RUNNING',"
              + " started_at = excluded.started_at, finished_at = null",
      nativeQuery = true)
  int upsertStarted(
      @Param("runId") String runId, @Param("step") String step, @Param("at") Instant at);

  /** Sets the final {@code status} of a step and its {@code finished_at}. */
  @Transactional
  @Modifying
  @Query(
      value =
          "update generation_run_steps set status = :status, finished_at = :at"
              + " where run_id = :runId and step = :step",
      nativeQuery = true)
  int finish(
      @Param("runId") String runId,
      @Param("step") String step,
      @Param("status") String status,
      @Param("at") Instant at);

  /**
   * Records a step the run passed without running, because its output was already saved, as {@code
   * SKIPPED} with start and finish both at {@code at}. Does nothing when a row already exists.
   * Returns the count written.
   */
  @Transactional
  @Modifying
  @Query(
      value =
          "insert into generation_run_steps (run_id, step, status, started_at, finished_at)"
              + " values (:runId, :step, 'SKIPPED', :at, :at)"
              + " on conflict (run_id, step) do nothing",
      nativeQuery = true)
  int insertSkippedIfAbsent(
      @Param("runId") String runId, @Param("step") String step, @Param("at") Instant at);
}
