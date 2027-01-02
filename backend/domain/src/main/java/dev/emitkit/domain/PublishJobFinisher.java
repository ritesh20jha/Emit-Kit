package dev.emitkit.domain;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.id.Ids;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the terminal status of a publish job and emits {@code PublishFinished} for it. It is the
 * only code that stores a terminal status on {@code publish_jobs}. Apps that need it import it
 * explicitly; it is not component-scanned.
 */
@Service
public class PublishJobFinisher {

  private final PublishJobRecordRepository jobs;
  private final ProjectPublishTargetRepository targets;
  private final ProjectRepository projects;
  private final DomainEventPublisher events;

  public PublishJobFinisher(
      PublishJobRecordRepository jobs,
      ProjectPublishTargetRepository targets,
      ProjectRepository projects,
      DomainEventPublisher events) {
    this.jobs = jobs;
    this.targets = targets;
    this.projects = projects;
    this.events = events;
  }

  /**
   * Records the outcome of a publish job. A job that is already terminal is left unchanged, so a
   * redelivered or duplicate run cannot overwrite the first result. A {@code SUCCEEDED} or {@code
   * FAILED} job also writes {@code PublishFinished} in the same transaction; {@code SKIPPED} writes
   * no event.
   *
   * @param jobId the publish job to finish
   * @param status the terminal status: SUCCEEDED, FAILED or SKIPPED
   * @param registryUrl the URL of the published version, or null
   * @param logRef the artifact key of the run's log, or null when no sandbox ran
   * @param failureCode the failure code carried in the event; not stored on the job
   * @throws IllegalArgumentException if {@code status} is not terminal
   * @throws AppException with {@link ErrorCode#NOT_FOUND} if the job does not exist
   * @throws IllegalStateException if the job's target or project row is missing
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
    Instant finishedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    job.finish(status, registryUrl, logRef, finishedAt);
    if (status == PublishJobStatus.SKIPPED) {
      return;
    }
    publishFinished(job, status, registryUrl, failureCode, finishedAt);
  }

  /**
   * Writes {@code PublishFinished} for a job that has just ended. A soft-deleted project still
   * publishes its event, because the job still finishes. A missing row is a broken reference, so it
   * fails the transaction rather than dropping the event.
   */
  private void publishFinished(
      PublishJobRecord job,
      PublishJobStatus status,
      @Nullable String registryUrl,
      @Nullable String failureCode,
      Instant finishedAt) {
    ProjectPublishTarget target =
        targets
            .findById(job.getTargetId())
            .orElseThrow(() ->
                new IllegalStateException(
                    "publish target " + job.getTargetId() + " does not exist"));
    Project project =
        projects
            .findByIdIncludingDeleted(target.getProjectId())
            .orElseThrow(() ->
                new IllegalStateException("project " + target.getProjectId() + " does not exist"));
    events.publish(
        new PublishFinished(
            Ids.newUlid(),
            project.getOrgId(),
            finishedAt,
            job.getId(),
            project.getId(),
            target.getId(),
            target.getGenerator().registry().name(),
            status.name(),
            registryUrl,
            failureCode));
  }
}
