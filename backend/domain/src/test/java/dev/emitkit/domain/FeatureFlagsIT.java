package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.flags.FeatureFlag;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

class FeatureFlagsIT extends PostgresIT {

  private static final String ORG_A = "01ORG_A";
  private static final String ORG_B = "01ORG_B";

  @Autowired private JdbcClient jdbc;

  private MutableClock clock;
  private FeatureFlags flags;

  @BeforeEach
  void setUp() {
    clock = new MutableClock(Instant.parse("2026-12-04T00:00:00Z"));
    flags = new FeatureFlags(jdbc, clock);
  }

  @Test
  void seededFlags_oneRowPerEnumValue_allOff() {
    List<Map<String, Object>> rows =
        jdbc.sql("SELECT key, enabled, org_allowlist FROM feature_flags").query().listOfRows();

    assertThat(rows).hasSize(FeatureFlag.values().length);
    assertThat(rows).extracting(row -> (String) row.get("key")).containsExactlyInAnyOrder(names());
    assertThat(rows)
        .allSatisfy(row -> {
          assertThat(row.get("enabled")).isEqualTo(false);
          assertThat(row.get("org_allowlist")).isNull();
        });
  }

  @Test
  void globalOn_enabledForAnyOrgAndForNull() {
    setEnabled(FeatureFlag.ANALYTICS, true);

    assertThat(flags.isEnabled(FeatureFlag.ANALYTICS, ORG_A)).isTrue();
    assertThat(flags.isEnabled(FeatureFlag.ANALYTICS, null)).isTrue();
  }

  @Test
  void orgAllowlisted_enabledOnlyForThatOrg() {
    setAllowlist(FeatureFlag.ANALYTICS, "[\"" + ORG_A + "\"]");

    assertThat(flags.isEnabled(FeatureFlag.ANALYTICS, ORG_A)).isTrue();
    assertThat(flags.isEnabled(FeatureFlag.ANALYTICS, ORG_B)).isFalse();
    assertThat(flags.isEnabled(FeatureFlag.ANALYTICS, null)).isFalse();
  }

  @Test
  void enabledFor_nullOrg_returnsGlobalOnly() {
    setEnabled(FeatureFlag.ANALYTICS, true);
    setAllowlist(FeatureFlag.AUDIT_LOG, "[\"" + ORG_A + "\"]");

    assertThat(flags.enabledFor(null)).isEqualTo(EnumSet.of(FeatureFlag.ANALYTICS));
    assertThat(flags.enabledFor(ORG_A))
        .isEqualTo(EnumSet.of(FeatureFlag.AUDIT_LOG, FeatureFlag.ANALYTICS));
  }

  @Test
  void noRow_isOff() {
    jdbc.sql("DELETE FROM feature_flags WHERE key = 'SCHEDULES'").update();

    assertThat(flags.isEnabled(FeatureFlag.SCHEDULES, null)).isFalse();
  }

  @Test
  void unknownKeyRow_isSkipped() {
    jdbc.sql("ALTER TABLE feature_flags DROP CONSTRAINT feature_flags_key_check").update();
    jdbc.sql("INSERT INTO feature_flags (key, enabled) VALUES ('FUTURE_FLAG', true)").update();
    setEnabled(FeatureFlag.ANALYTICS, true);

    assertThat(flags.enabledFor(null)).isEqualTo(EnumSet.of(FeatureFlag.ANALYTICS));
  }

  @Test
  void allowlistNotAnArray_rejectedByCheck() {
    assertThatThrownBy(() -> setAllowlist(FeatureFlag.ANALYTICS, "{\"a\":1}"))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void cacheRefreshesAfter30Seconds() {
    assertThat(flags.isEnabled(FeatureFlag.ANALYTICS, null)).isFalse();

    setEnabled(FeatureFlag.ANALYTICS, true);
    clock.advance(Duration.ofSeconds(29));
    assertThat(flags.isEnabled(FeatureFlag.ANALYTICS, null)).isFalse();

    clock.advance(Duration.ofSeconds(1));
    assertThat(flags.isEnabled(FeatureFlag.ANALYTICS, null)).isTrue();
  }

  private void setEnabled(FeatureFlag flag, boolean enabled) {
    jdbc.sql("UPDATE feature_flags SET enabled = :enabled, updated_at = now() WHERE key = :key")
        .param("enabled", enabled)
        .param("key", flag.name())
        .update();
  }

  private void setAllowlist(FeatureFlag flag, String json) {
    jdbc.sql(
            "UPDATE feature_flags SET org_allowlist = CAST(:allowlist AS jsonb), updated_at = now()"
                + " WHERE key = :key")
        .param("allowlist", json)
        .param("key", flag.name())
        .update();
  }

  private static String[] names() {
    return Arrays.stream(FeatureFlag.values()).map(Enum::name).toArray(String[]::new);
  }

  /** A clock the test moves by hand. */
  static final class MutableClock extends Clock {

    private Instant now;

    MutableClock(Instant start) {
      this.now = start;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
