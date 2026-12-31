package dev.emitkit.worker.notify;

import dev.emitkit.common.events.DomainEvent;

/**
 * Sends an event to a fixed recipient, bypassing rules and channels. The dispatcher publishes a
 * direct job for an event that a handler supports, before it checks any notification flag. The
 * handler checks its own feature flag. INV-02's invite email is the first implementation.
 */
public interface DirectNotificationHandler {

  /** True when this handler owns the event. At most one handler may support a given event. */
  boolean supports(DomainEvent event);

  /**
   * Sends the event. Throws {@link TransientSendException} (or any other RuntimeException) to
   * retry, and {@link PermanentSendException} to stop. A secret, link or address must never appear
   * in an exception message.
   */
  void send(DomainEvent event);
}
