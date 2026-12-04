package dev.emitkit.api.flags;

import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Lets an IT flip feature flags. Import this class, then autowire {@link FlagSwitch}. The flag rows
 * live in the test database, so call {@link FlagSwitch#resetAll()} in each test class's
 * {@code @BeforeEach}.
 *
 * <p>{@link FeatureFlags} caches the table for 30 s. Every {@link FlagSwitch} call moves a {@link
 * MutableClock} past that window, so a flip is visible on the next request.
 *
 * <p>A {@code @WebMvcTest} slice that hits a non-global flagged route fails at request time. The
 * interceptor's collaborators are {@code @Lazy}, and {@link FlagOrgResolver} is not in the slice.
 * So flagged-route tests use {@code @SpringBootTest} with {@code @Import(FlagTestSupport.class)}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class FlagTestSupport {

  /** Longer than {@link FeatureFlags}' 30 s cache, so the next check reloads the table. */
  static final Duration PAST_CACHE = Duration.ofSeconds(31);

  @Bean
  FlagSwitch flagSwitch(JdbcClient jdbc) {
    return new FlagSwitch(jdbc, new MutableClock(Instant.parse("2026-12-04T00:00:00Z")));
  }

  /**
   * Primary, so the interceptor and the controllers use it. The name differs from the production
   * {@code featureFlags} bean because bean overriding is off.
   */
  @Bean
  @Primary
  FeatureFlags testFeatureFlags(JdbcClient jdbc, FlagSwitch flagSwitch) {
    return new FeatureFlags(jdbc, flagSwitch.clock());
  }

  /** Writes the flag table and moves the clock past the cache after each write. */
  public static final class FlagSwitch {

    private final JdbcClient jdbc;
    private final MutableClock clock;

    FlagSwitch(JdbcClient jdbc, MutableClock clock) {
      this.jdbc = jdbc;
      this.clock = clock;
    }

    /** Turns {@code flag} on or off for every organization and clears its allowlist. */
    public void set(FeatureFlag flag, boolean enabled) {
      jdbc.sql(
              "UPDATE feature_flags SET enabled = :enabled, org_allowlist = NULL, updated_at = now()"
                  + " WHERE key = :key")
          .param("enabled", enabled)
          .param("key", flag.name())
          .update();
      clock.advance(PAST_CACHE);
    }

    /** Turns {@code flag} off globally and allows it for exactly {@code orgIds}. */
    public void allowOrgs(FeatureFlag flag, String... orgIds) {
      String json =
          Arrays.stream(orgIds)
              .map(id -> "\"" + id + "\"")
              .collect(Collectors.joining(",", "[", "]"));
      jdbc.sql(
              "UPDATE feature_flags SET enabled = false,"
                  + " org_allowlist = CAST(:allowlist AS jsonb), updated_at = now()"
                  + " WHERE key = :key")
          .param("allowlist", json)
          .param("key", flag.name())
          .update();
      clock.advance(PAST_CACHE);
    }

    /** Turns every flag off and clears every allowlist. */
    public void resetAll() {
      jdbc.sql("UPDATE feature_flags SET enabled = false, org_allowlist = NULL, updated_at = now()")
          .update();
      clock.advance(PAST_CACHE);
    }

    Clock clock() {
      return clock;
    }
  }

  /** A clock the test moves by hand. */
  static final class MutableClock extends Clock {

    private volatile Instant now;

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
