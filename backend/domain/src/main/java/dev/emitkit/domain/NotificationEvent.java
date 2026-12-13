package dev.emitkit.domain;

/**
 * The events a notification rule can match, in the order of v2 section 7. Stored by name in {@code
 * notification_rules.event}.
 */
public enum NotificationEvent {
  RUN_FAILED,
  RUN_SUCCEEDED,
  PR_OPENED,
  RELEASE_TAGGED,
  APPROVAL_REQUIRED,
  PUBLISH_FAILED,
  PUBLISH_SUCCEEDED
}
