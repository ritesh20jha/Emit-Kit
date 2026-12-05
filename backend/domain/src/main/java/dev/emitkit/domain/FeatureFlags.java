package dev.emitkit.domain;

import dev.emitkit.common.flags.FeatureFlag;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads the {@code feature_flags} table. A flag is on for an organization when {@code enabled} is
 * true, or when the organization is listed in {@code org_allowlist}. A missing row is off. A row
 * whose key is not a {@link FeatureFlag} is skipped, so an older app can run against a newer
 * migration.
 *
 * <p>The table is read with one query into an immutable snapshot that lasts {@link #TTL}. The first
 * call after that reloads it. If a reload throws, the exception propagates and the next call tries
 * again.
 *
 * <p>Not a Spring bean. Each application declares one with {@code new FeatureFlags(jdbc,
 * Clock.systemUTC())}.
 */
public class FeatureFlags {

  static final Duration TTL = Duration.ofSeconds(30);

  private static final Map<String, FeatureFlag> BY_KEY =
      Arrays.stream(FeatureFlag.values())
          .collect(Collectors.toMap(Enum::name, Function.identity()));

  private final JdbcClient jdbc;
  private final Clock clock;
  private volatile Snapshot snapshot;

  public FeatureFlags(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /**
   * Whether {@code flag} is on for {@code orgId}. {@code orgId} is the organization that owns the
   * resource being acted on. Pass {@code null} where there is no organization, which checks only
   * the global switch.
   */
  public boolean isEnabled(FeatureFlag flag, @Nullable String orgId) {
    Snapshot current = current();
    if (current.global().contains(flag)) {
      return true;
    }
    return orgId != null && current.allowlists().getOrDefault(flag, Set.of()).contains(orgId);
  }

  /** The flags on for {@code orgId}, or only the global switches when {@code orgId} is null. */
  public Set<FeatureFlag> enabledFor(@Nullable String orgId) {
    Snapshot current = current();
    EnumSet<FeatureFlag> enabled = EnumSet.noneOf(FeatureFlag.class);
    enabled.addAll(current.global());
    if (orgId != null) {
      current
          .allowlists()
          .forEach((flag, orgs) -> {
            if (orgs.contains(orgId)) {
              enabled.add(flag);
            }
          });
    }
    return enabled;
  }

  private Snapshot current() {
    Snapshot current = snapshot;
    return isFresh(current) ? current : reload();
  }

  private synchronized Snapshot reload() {
    Snapshot current = snapshot;
    if (!isFresh(current)) {
      current = load();
      snapshot = current;
    }
    return current;
  }

  private boolean isFresh(@Nullable Snapshot current) {
    return current != null && clock.instant().isBefore(current.loadedAt().plus(TTL));
  }

  private Snapshot load() {
    Instant loadedAt = clock.instant();
    Set<FeatureFlag> global = EnumSet.noneOf(FeatureFlag.class);
    Map<FeatureFlag, Set<String>> allowlists = new EnumMap<>(FeatureFlag.class);
    jdbc.sql(
            "SELECT f.key, f.enabled, a.org_id"
                + " FROM feature_flags f"
                + " LEFT JOIN LATERAL jsonb_array_elements_text(f.org_allowlist) AS a(org_id)"
                + " ON true")
        .query((rs, rowNum) ->
            new Row(rs.getString("key"), rs.getBoolean("enabled"), rs.getString("org_id")))
        .list()
        .forEach(row -> {
          FeatureFlag flag = BY_KEY.get(row.key());
          if (flag == null) {
            return;
          }
          if (row.enabled()) {
            global.add(flag);
          }
          if (row.orgId() != null) {
            allowlists.computeIfAbsent(flag, k -> new HashSet<>()).add(row.orgId());
          }
        });
    return new Snapshot(
        Collections.unmodifiableSet(global), Collections.unmodifiableMap(allowlists), loadedAt);
  }

  private record Row(String key, boolean enabled, @Nullable String orgId) {}

  private record Snapshot(
      Set<FeatureFlag> global, Map<FeatureFlag, Set<String>> allowlists, Instant loadedAt) {}
}
