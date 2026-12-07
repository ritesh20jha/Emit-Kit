package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.springframework.lang.Nullable;

/**
 * The cron schedule of one spec source. Maps to {@code run_schedules}. A source has at most one
 * schedule, and deleting the source deletes it. The cron is always stored as six fields (seconds
 * first), and the timezone is an IANA zone id that only drives the cron.
 */
@Entity
@Table(name = "run_schedules")
public class RunSchedule extends BaseEntity {

  @Column(name = "spec_source_id", nullable = false, updatable = false, length = 26)
  private String specSourceId;

  @Column(name = "cron", nullable = false, length = 128)
  private String cron;

  @Column(name = "timezone", nullable = false, length = 64)
  private String timezone;

  @Column(name = "enabled", nullable = false)
  private boolean enabled;

  @Column(name = "skip_if_unchanged", nullable = false)
  private boolean skipIfUnchanged;

  @Column(name = "last_fired_at")
  private Instant lastFiredAt;

  @Column(name = "next_fire_at", nullable = false)
  private Instant nextFireAt;

  @Column(name = "created_by", nullable = false, updatable = false, length = 26)
  private String createdBy;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected RunSchedule() {}

  /**
   * Creates a schedule.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param specSourceId the source this schedule runs
   * @param cron the cron expression, as six fields
   * @param timezone the IANA zone id the cron is evaluated in
   * @param enabled whether the schedule fires
   * @param skipIfUnchanged whether a fire is skipped when the spec has not changed
   * @param nextFireAt the first fire time after the schedule was written
   * @param createdBy the id of the user who created the schedule
   */
  public RunSchedule(
      @Nullable String id,
      String specSourceId,
      String cron,
      String timezone,
      boolean enabled,
      boolean skipIfUnchanged,
      Instant nextFireAt,
      String createdBy) {
    super(id);
    this.specSourceId = specSourceId;
    this.cron = cron;
    this.timezone = timezone;
    this.enabled = enabled;
    this.skipIfUnchanged = skipIfUnchanged;
    this.nextFireAt = nextFireAt;
    this.createdBy = createdBy;
  }

  public String getSpecSourceId() {
    return specSourceId;
  }

  public String getCron() {
    return cron;
  }

  public void setCron(String cron) {
    this.cron = cron;
  }

  public String getTimezone() {
    return timezone;
  }

  public void setTimezone(String timezone) {
    this.timezone = timezone;
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public boolean isSkipIfUnchanged() {
    return skipIfUnchanged;
  }

  public void setSkipIfUnchanged(boolean skipIfUnchanged) {
    this.skipIfUnchanged = skipIfUnchanged;
  }

  @Nullable
  public Instant getLastFiredAt() {
    return lastFiredAt;
  }

  public void setLastFiredAt(@Nullable Instant lastFiredAt) {
    this.lastFiredAt = lastFiredAt;
  }

  public Instant getNextFireAt() {
    return nextFireAt;
  }

  public void setNextFireAt(Instant nextFireAt) {
    this.nextFireAt = nextFireAt;
  }

  public String getCreatedBy() {
    return createdBy;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
