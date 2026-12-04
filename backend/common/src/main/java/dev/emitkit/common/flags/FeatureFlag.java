package dev.emitkit.common.flags;

/**
 * A v2 feature flag. The enum name is the key in {@code feature_flags.key}. A new flag needs a new
 * migration that widens the CHECK on that column and inserts its row. Order is part of the API:
 * {@code /me} lists the flags in ordinal order.
 */
public enum FeatureFlag {
  MULTI_SPEC,
  SPEC_URL,
  API_TOKENS,
  INVITES,
  AUDIT_LOG,
  NOTIFICATIONS,
  IN_APP_FEED,
  SCHEDULES,
  PR_PREVIEWS,
  SDK_GO,
  SDK_CSHARP,
  SDK_KOTLIN,
  OUTPUT_POSTMAN,
  OUTPUT_MOCK,
  OUTPUT_REACT_QUERY,
  OUTPUT_DOCS_SITE,
  SDK_TESTS,
  TEMPLATE_OVERRIDES,
  DIRECT_PUBLISH,
  ANALYTICS,
  OPS_HEALTH
}
