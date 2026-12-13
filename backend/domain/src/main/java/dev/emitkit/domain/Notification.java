package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * One row of a user's in-app feed. Maps to {@code notifications}. Rows are written by {@link
 * NotificationRepository#insertIfAbsent} with a native insert, and the read marker and retention
 * use bulk queries, so every column is {@code updatable = false} and this entity is read-only.
 */
@Entity
@Table(name = "notifications")
public class Notification extends BaseEntity {

  @Column(name = "user_id", nullable = false, updatable = false, length = 26)
  private String userId;

  @Column(name = "org_id", nullable = false, updatable = false, length = 26)
  private String orgId;

  @Enumerated(EnumType.STRING)
  @Column(name = "event", nullable = false, updatable = false, length = 32)
  private NotificationEvent event;

  @Column(name = "source_event_id", nullable = false, updatable = false, length = 26)
  private String sourceEventId;

  @Column(name = "title", nullable = false, updatable = false, length = 200)
  private String title;

  @Column(name = "body", nullable = false, updatable = false, length = 1000)
  private String body;

  @Column(name = "link", nullable = false, updatable = false, length = 500)
  private String link;

  @Column(name = "read_at", updatable = false)
  private Instant readAt;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  protected Notification() {}

  public String getUserId() {
    return userId;
  }

  public String getOrgId() {
    return orgId;
  }

  public NotificationEvent getEvent() {
    return event;
  }

  public String getSourceEventId() {
    return sourceEventId;
  }

  public String getTitle() {
    return title;
  }

  public String getBody() {
    return body;
  }

  public String getLink() {
    return link;
  }

  /** When the user read the row, or {@code null} while it is unread. */
  public Instant getReadAt() {
    return readAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
