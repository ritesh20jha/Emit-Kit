package dev.emitkit.domain;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the terminal status of a publish job. It is the only code that stores a terminal status on
 * {@code publish_jobs}. The API and worker apps import this class explicitly; it is not
 * component-scanned.
 */
@Service
public class PublishJobFinisher {

  private final PublishJobRecordRepository jobs;

  public PublishJobFinisher(PublishJobRecordRepository jobs) {
    this.jobs = jobs;
  }

  /**
   * Records the outcome of a publish job. A job that is already terminal is left unchanged, so a
   * redelivered or duplicate run cannot overwrite the first result.
   *
   * @param jobId the publish job to finish
   * @param status the terminal status: SUCCEEDED, FAILED or SKIPPED
   * @param registryUrl the URL of the published version, or null
   * @param logRef the artifact key of the run's log, or null when no sandbox ran
   * @param failureCode the failure code for the event; not stored here
   * @throws IllegalArgumentException if {@code status} is not terminal
   * @throws AppException with {@link ErrorCode#NOT_FOUND} if the job does not exist
   */
  @Transactional
  public void finish(
      String jobId,
      PublishJobStatus status,
      @Nullable String registryUrl,
      @Nullable String logRef,
      @Nullable String failureCode) {
    if (!status.isTerminal()) {
      throw new IllegalArgumentException("status must be terminal, was " + status);
    }
    PublishJobRecord job =
        jobs.findByIdForUpdate(jobId)
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "publish job not found"));
    if (job.getStatus().isTerminal()) {
      return;
    }
    job.finish(status, registryUrl, logRef, Instant.now().truncatedTo(ChronoUnit.MICROS));
  }
}
