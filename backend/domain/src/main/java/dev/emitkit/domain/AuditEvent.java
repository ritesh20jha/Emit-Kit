package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.lang.Nullable;

/**
 * One audited action. Maps to {@code audit_events}. A row is written once and never changed: the
 * V12 trigger refuses UPDATE, DELETE and TRUNCATE, so every column is {@code updatable = false}. A
 * {@code null} {@code orgId} is platform scope.
 */
@Entity
@Table(name = "audit_events")
public class AuditEvent extends BaseEntity {

  @Column(name = "org_id", updatable = false, length = 26)
  private String orgId;

  @Enumerated(EnumType.STRING)
  @Column(name = "actor_type", nullable = false, updatable = false, length = 16)
  private AuditActorType actorType;

  @Column(name = "actor_id", updatable = false, length = 255)
  private String actorId;

  @Column(name = "action", nullable = false, updatable = false, length = 64)
  private String action;

  @Column(name = "target_type", updatable = false, length = 64)
  private String targetType;

  @Column(name = "target_id", updatable = false, length = 255)
  private String targetId;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "metadata", nullable = false, updatable = false)
  private Map<String, Object> metadata;

  @Column(name = "ip", updatable = false, length = 45)
  private String ip;

  @Column(name = "user_agent", updatable = false, length = 512)
  private String userAgent;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  protected AuditEvent() {}

  /**
   * Creates an audit row.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param orgId the organization, or {@code null} for platform scope
   * @param createdAt when the action happened. Truncated to the microseconds PostgreSQL stores, so
   *     keyset pagination compares equal values.
   */
  public AuditEvent(
      @Nullable String id,
      @Nullable String orgId,
      AuditActorType actorType,
      @Nullable String actorId,
      String action,
      @Nullable String targetType,
      @Nullable String targetId,
      Map<String, Object> metadata,
      @Nullable String ip,
      @Nullable String userAgent,
      Instant createdAt) {
    super(id);
    this.orgId = orgId;
    this.actorType = actorType;
    this.actorId = actorId;
    this.action = action;
    this.targetType = targetType;
    this.targetId = targetId;
    this.metadata = metadata;
    this.ip = ip;
    this.userAgent = userAgent;
    this.createdAt = createdAt.truncatedTo(ChronoUnit.MICROS);
  }

  public String getOrgId() {
    return orgId;
  }

  public AuditActorType getActorType() {
    return actorType;
  }

  public String getActorId() {
    return actorId;
  }

  public String getAction() {
    return action;
  }

  public String getTargetType() {
    return targetType;
  }

  public String getTargetId() {
    return targetId;
  }

  public Map<String, Object> getMetadata() {
    return metadata;
  }

  public String getIp() {
    return ip;
  }

  public String getUserAgent() {
    return userAgent;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
