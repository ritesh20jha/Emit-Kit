package dev.emitkit.worker.publish;

import org.springframework.lang.Nullable;

/**
 * The result of one publish run.
 *
 * @param status the terminal status the job ends with
 * @param registryUrl the URL of the published version, set on success when it is known
 */
public record PublishOutcome(Status status, @Nullable String registryUrl) {

  /** The terminal statuses a publish run can end with. */
  public enum Status {
    SUCCEEDED,
    FAILED,
    SKIPPED
  }
}
