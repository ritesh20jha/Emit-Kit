package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * A place notifications are delivered to: an email list, a Slack webhook or a Discord webhook. The
 * target is stored encrypted in {@code targetEnc}, bound to this row. Maps to {@code
 * notification_channels}.
 */
@Entity
@Table(name = "notification_channels")
public class NotificationChannel extends BaseEntity {

  /** The longest stored delivery error; longer messages are cut to this length. */
  static final int MAX_ERROR_LENGTH = 1000;

  @Column(name = "org_id", nullable = false, length = 26)
  private String orgId;

  @Enumerated(EnumType.STRING)
  @Column(name = "kind", nullable = false, length = 16)
  private NotificationChannelKind kind;

  @Column(name = "name", nullable = false, length = 255)
  private String name;

  @Column(name = "target_enc", nullable = false)
  private String targetEnc;

  @Column(name = "enabled", nullable = false)
  private boolean enabled;

  @Column(name = "last_error", length = MAX_ERROR_LENGTH)
  private String lastError;

  @Column(name = "last_error_at")
  private Instant lastErrorAt;

  @Column(name = "created_by", nullable = false, length = 26)
  private String createdBy;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected NotificationChannel() {}

  /**
   * Creates a channel. The id is known before the first write, so the target can be encrypted
   * against it.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param targetEnc the encrypted, normalised target
   */
  public NotificationChannel(
      String id,
      String orgId,
      NotificationChannelKind kind,
      String name,
      String targetEnc,
      boolean enabled,
      String createdBy) {
    super(id);
    this.orgId = orgId;
    this.kind = kind;
    this.name = name;
    this.targetEnc = targetEnc;
    this.enabled = enabled;
    this.createdBy = createdBy;
    this.createdAt = now();
    this.updatedAt = createdAt;
  }

  /** Changes the display name. */
  public void rename(String name) {
    this.name = name;
    touch();
  }

  /** Turns delivery on or off. A disabled channel keeps its rules and its stored target. */
  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
    touch();
  }

  /** Replaces the encrypted target. The caller encrypts it against this row's id. */
  public void replaceTarget(String targetEnc) {
    this.targetEnc = targetEnc;
    touch();
  }

  /**
   * Records a failed delivery. Only the error fields change; {@code updatedAt} is for the user's
   * edits.
   */
  public void recordError(String message, Instant now) {
    this.lastError =
        message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
    this.lastErrorAt = now;
  }

  /** Clears the last recorded delivery error. */
  public void clearError() {
    this.lastError = null;
    this.lastErrorAt = null;
  }

  public String getOrgId() {
    return orgId;
  }

  public NotificationChannelKind getKind() {
    return kind;
  }

  public String getName() {
    return name;
  }

  public String getTargetEnc() {
    return targetEnc;
  }

  public boolean isEnabled() {
    return enabled;
  }

  public String getLastError() {
    return lastError;
  }

  public Instant getLastErrorAt() {
    return lastErrorAt;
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

  private void touch() {
    this.updatedAt = now();
  }

  private static Instant now() {
    return Instant.now().truncatedTo(ChronoUnit.MICROS);
  }
}
