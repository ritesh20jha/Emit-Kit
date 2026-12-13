package dev.emitkit.domain;

/** Where a notification channel delivers. Stored by name in {@code notification_channels.kind}. */
public enum NotificationChannelKind {
  EMAIL,
  SLACK,
  DISCORD
}
