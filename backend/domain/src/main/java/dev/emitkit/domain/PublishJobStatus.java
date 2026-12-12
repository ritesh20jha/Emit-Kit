package dev.emitkit.domain;

/** The state of one publish job. Stored by name in {@code publish_jobs.status}. */
public enum PublishJobStatus {
  QUEUED,
  RUNNING,
  SUCCEEDED,
  FAILED,
  SKIPPED;

  /** Whether the job has stopped, so a new job for the same run and target may be queued. */
  public boolean isTerminal() {
    return this == SUCCEEDED || this == FAILED || this == SKIPPED;
  }
}
