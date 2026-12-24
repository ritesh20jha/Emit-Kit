package dev.emitkit.domain;

/**
 * When a publish target publishes. {@code ON_MERGE} publishes with each merged version; {@code
 * MANUAL} publishes only when asked. Stored by name in {@code project_publish_targets.mode}.
 */
public enum PublishMode {
  ON_MERGE,
  MANUAL
}
