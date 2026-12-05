package dev.emitkit.api.audit;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Builds audit metadata that names what changed without recording the values. A secret or a
 * configuration value never reaches an audit row through these helpers.
 */
public final class AuditMetadata {

  private static final String CHANGED_FIELDS = "changedFields";

  private AuditMetadata() {}

  /**
   * The keys whose values differ between {@code before} and {@code after}, sorted. A key present on
   * one side only counts as changed, even when its value there is {@code null}. The values are not
   * returned.
   */
  public static List<String> changedFields(Map<String, ?> before, Map<String, ?> after) {
    TreeSet<String> keys = new TreeSet<>(before.keySet());
    keys.addAll(after.keySet());
    return keys.stream()
        .filter(key ->
            before.containsKey(key) != after.containsKey(key)
                || !Objects.equals(before.get(key), after.get(key)))
        .toList();
  }

  /** Metadata that lists the changed field names under {@code changedFields}. */
  public static Map<String, Object> changed(List<String> fieldNames) {
    return Map.of(CHANGED_FIELDS, List.copyOf(fieldNames));
  }
}
