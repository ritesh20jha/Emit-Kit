package dev.emitkit.domain;

/**
 * The state of one step of a run. Stored by name in {@code generation_run_steps.status}. A step is
 * {@code RUNNING} from its start until it finishes, or {@code SKIPPED} when the run never reached
 * it.
 */
public enum StepRunStatus {
  RUNNING,
  SUCCESS,
  FAILED,
  SKIPPED,
  CANCELLED
}
