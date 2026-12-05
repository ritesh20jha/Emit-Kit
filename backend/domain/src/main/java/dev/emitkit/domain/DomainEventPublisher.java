package dev.emitkit.domain;

import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes domain events to the transactional outbox (NTF-01). The row commits or rolls back with the
 * caller's business change, so an event is published exactly when its change is. The API and worker
 * apps import this class explicitly; it is not component-scanned.
 */
@Component
public class DomainEventPublisher {

  private final OutboxEventRepository outbox;

  public DomainEventPublisher(OutboxEventRepository outbox) {
    this.outbox = outbox;
  }

  /**
   * Inserts one outbox row for the event. Must run inside an existing transaction.
   *
   * @param event the event to publish
   * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is
   *     active
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void publish(DomainEvent event) {
    outbox.save(
        new OutboxEvent(
            event.id(),
            event.type(),
            event.orgId(),
            DomainEventCodec.toJson(event),
            event.occurredAt()));
  }
}
