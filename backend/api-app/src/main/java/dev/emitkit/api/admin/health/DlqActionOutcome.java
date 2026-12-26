package dev.emitkit.api.admin.health;

/** What a DLQ action did with the message. */
public enum DlqActionOutcome {
  /** Published back to the queue its work came from. */
  REQUEUED,
  /** Removed from the dead-letter queue for good. */
  DISCARDED
}
