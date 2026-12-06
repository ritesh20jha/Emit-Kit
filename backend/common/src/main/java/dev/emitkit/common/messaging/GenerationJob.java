package dev.emitkit.common.messaging;

import org.jspecify.annotations.Nullable;

/**
 * Work item published to {@link Queues#JOBS_EXCHANGE}.
 *
 * @param runId the generation run this job belongs to
 * @param attempt the number of earlier retries; 0 for the first delivery
 * @param specSourceId the spec source of the run, or {@code null} for a job written before sources
 *     existed, and for retries, which the worker re-publishes without it. For logs only: the worker
 *     resolves the source from the run row.
 */
public record GenerationJob(String runId, int attempt, @Nullable String specSourceId) {

  /** A job without a spec source id, as an in-flight message written before sources existed. */
  public GenerationJob(String runId, int attempt) {
    this(runId, attempt, null);
  }
}
