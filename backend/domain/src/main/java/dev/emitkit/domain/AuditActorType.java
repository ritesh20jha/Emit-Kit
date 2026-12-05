package dev.emitkit.domain;

/** Who performed an audited action. Stored by name in {@code audit_events.actor_type}. */
public enum AuditActorType {
  USER,
  TOKEN,
  SYSTEM,
  WEBHOOK
}
