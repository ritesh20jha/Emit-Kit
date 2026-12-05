package dev.emitkit.domain;

/**
 * The state of one step of a run. Stored by name in {@code generation_run_steps.status}. A step is
 * {@code RUNNING} from its start until it finishes. {@code SKIPPED} marks a step the run passed
 * without running because its output was already saved; a step the run never reaches has no row. A
 * row can stay {@code RUNNING} after its run has ended, so check the run's status before reading
 * {@code RUNNING} as in progress.
 */
public enum StepRunStatus {
  RUNNING,
  SUCCESS,
  FAILED,
  SKIPPED,
  CANCELLED
}
