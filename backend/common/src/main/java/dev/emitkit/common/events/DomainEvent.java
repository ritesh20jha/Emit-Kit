package dev.emitkit.common.events;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A domain event that is written to the outbox in the same transaction as the change it describes.
 * Each permitted record carries its {@code data} fields as components, after {@link #id()}, {@link
 * #orgId()} and {@link #occurredAt()}.
 */
public sealed interface DomainEvent
    permits RunFinished,
        ApprovalRequested,
        PrOpened,
        ReleaseTagged,
        PublishFinished,
        InviteCreated,
        TestNotification {

  /** The event id, a ULID. Consumers dedupe on it. */
  String id();

  /** The id of the organization that owns the event. */
  String orgId();

  /** When the change happened, in UTC. */
  Instant occurredAt();

  /**
   * The project the event is about. Records with a projectId component override this; InviteCreated
   * and TestNotification return null.
   */
  default @Nullable String projectId() {
    return null;
  }

  /** The event type name, equal to the record's simple name and to the AMQP routing key. */
  default String type() {
    return getClass().getSimpleName();
  }
}
