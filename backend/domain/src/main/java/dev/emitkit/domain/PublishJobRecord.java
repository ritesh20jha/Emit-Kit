package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * One attempt to publish a run's SDK to a target. At most one active (QUEUED or RUNNING) job per
 * run and target, enforced by {@code publish_jobs_active_uq}. Maps to {@code publish_jobs}.
 */
@Entity
@Table(name = "publish_jobs")
public class PublishJobRecord extends BaseEntity {

  @Column(name = "run_id", nullable = false, length = 26)
  private String runId;

  @Column(name = "target_id", nullable = false, length = 26)
  private String targetId;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private PublishJobStatus status;

  @Column(name = "registry_url")
  private String registryUrl;

  @Column(name = "log_ref")
  private String logRef;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  protected PublishJobRecord() {}

  /**
   * Creates a job in state {@code QUEUED}.
   *
   * @param id the ULID to use, or {@code null} to generate one
   */
  public PublishJobRecord(String id, String runId, String targetId) {
    super(id);
    this.runId = runId;
    this.targetId = targetId;
    this.status = PublishJobStatus.QUEUED;
    this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
  }

  public String getRunId() {
    return runId;
  }

  public String getTargetId() {
    return targetId;
  }

  public PublishJobStatus getStatus() {
    return status;
  }

  public String getRegistryUrl() {
    return registryUrl;
  }

  public String getLogRef() {
    return logRef;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getFinishedAt() {
    return finishedAt;
  }

  public void markRunning() {
    this.status = PublishJobStatus.RUNNING;
  }

  /** Records the outcome. {@code status} is expected to be terminal. */
  public void finish(
      PublishJobStatus status, String registryUrl, String logRef, Instant finishedAt) {
    this.status = status;
    this.registryUrl = registryUrl;
    this.logRef = logRef;
    this.finishedAt = finishedAt;
  }
}
