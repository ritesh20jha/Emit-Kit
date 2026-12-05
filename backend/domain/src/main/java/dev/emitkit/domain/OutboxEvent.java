package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One domain event waiting to be relayed to RabbitMQ (NTF-01). Maps to {@code outbox_events}. The
 * id is the event id, and the payload is the whole JSON envelope from {@code DomainEventCodec}.
 */
@Entity
@Table(name = "outbox_events")
public class OutboxEvent extends BaseEntity {

  @Column(name = "type", nullable = false, updatable = false, length = 32)
  private String type;

  @Column(name = "org_id", nullable = false, updatable = false, length = 26)
  private String orgId;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "payload", nullable = false, updatable = false)
  private String payload;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "published_at")
  private Instant publishedAt;

  @Column(name = "attempts", nullable = false)
  private int attempts;

  protected OutboxEvent() {}

  /**
   * Creates an unpublished outbox row.
   *
   * @param id the event id, which is also the row id
   * @param type the event type, which is also the routing key
   * @param orgId the organization that owns the event
   * @param payload the JSON envelope
   * @param createdAt when the event occurred
   */
  public OutboxEvent(String id, String type, String orgId, String payload, Instant createdAt) {
    super(id);
    this.type = type;
    this.orgId = orgId;
    this.payload = payload;
    this.createdAt = createdAt;
  }

  /** Records that the relay confirmed the message. */
  public void markPublished(Instant now) {
    this.publishedAt = now;
  }

  /** Records one failed send attempt. */
  public void recordFailedAttempt() {
    attempts++;
  }

  public String getType() {
    return type;
  }

  public String getPayload() {
    return payload;
  }
}
