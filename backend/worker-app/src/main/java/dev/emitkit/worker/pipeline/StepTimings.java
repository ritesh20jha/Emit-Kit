package dev.emitkit.worker.pipeline;

import dev.emitkit.domain.GenerationRunStepRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.StepRunStatus;
import java.time.Instant;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Records when each step of a generation run started and ended, in generation_run_steps. */
@Component
public class StepTimings {

  private final GenerationRunStepRepository steps;

  public StepTimings(GenerationRunStepRepository steps) {
    this.steps = steps;
  }

  /** Records that {@code step} started at {@code at}. A retried step replaces its earlier row. */
  @Transactional
  public void started(String runId, StepName step, Instant at) {
    steps.upsertStarted(runId, step.name(), at);
  }

  /** Records that {@code step} ended at {@code at} with {@code status}. */
  @Transactional
  public void finished(String runId, StepName step, StepRunStatus status, Instant at) {
    steps.finish(runId, step.name(), status.name(), at);
  }

  /** Records that the run passed {@code step} without running it, because it was already saved. */
  @Transactional
  public void skipped(String runId, StepName step, Instant at) {
    steps.insertSkippedIfAbsent(runId, step.name(), at);
  }
}
