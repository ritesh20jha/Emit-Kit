package dev.emitkit.worker.notify;

import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Shared support for the NTF-04 worker tests. Import {@link Config} into a {@code @SpringBootTest},
 * then autowire {@link FlagSwitch} and {@link FakeInviteHandler}. The static helpers stop, start
 * and purge listeners and queues by name, so a later test can stop the deliverer before it reads
 * {@code notifications.deliver} directly. A listener id that is not registered is skipped, so the
 * same helper works before the deliverer exists.
 */
public final class NotificationTestSupport {

  private NotificationTestSupport() {}

  /**
   * The test beans: a flag switch, a {@link FeatureFlags} that follows it, and a fake direct
   * handler.
   */
  @TestConfiguration(proxyBeanMethods = false)
  public static class Config {

    @Bean
    FlagSwitch flagSwitch(JdbcClient jdbc) {
      return new FlagSwitch(jdbc, new MutableClock(Instant.parse("2026-12-04T00:00:00Z")));
    }

    /**
     * Primary, so the dispatcher and the deliverer read the switchable instance. The production
     * {@code featureFlags} bean stays registered under its own name.
     */
    @Bean
    @Primary
    FeatureFlags testFeatureFlags(JdbcClient jdbc, FlagSwitch flagSwitch) {
      return new FeatureFlags(jdbc, flagSwitch.clock());
    }

    @Bean
    FakeInviteHandler fakeInviteHandler() {
      return new FakeInviteHandler();
    }
  }

  /** Writes the feature flag table, then moves the clock past the 30 s cache of FeatureFlags. */
  public static final class FlagSwitch {

    /** Longer than the 30 s {@link FeatureFlags} cache, so the next check reloads the table. */
    static final Duration PAST_CACHE = Duration.ofSeconds(31);

    private final JdbcClient jdbc;
    private final MutableClock clock;

    FlagSwitch(JdbcClient jdbc, MutableClock clock) {
      this.jdbc = jdbc;
      this.clock = clock;
    }

    /** Turns NOTIFICATIONS off globally and allows it for exactly {@code orgIds}. */
    public void allowOrgs(String... orgIds) {
      String json =
          Arrays.stream(orgIds)
              .map(id -> "\"" + id + "\"")
              .collect(Collectors.joining(",", "[", "]"));
      jdbc.sql(
              "UPDATE feature_flags SET enabled = false,"
                  + " org_allowlist = CAST(:allowlist AS jsonb), updated_at = now()"
                  + " WHERE key = :key")
          .param("allowlist", json)
          .param("key", FeatureFlag.NOTIFICATIONS.name())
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

  /**
   * Stands in for a {@code DirectNotificationHandler} (INV-02 adds the real one). It supports
   * {@link InviteCreated} only while {@link #enabled} is true, and it can be made to throw from
   * {@code supports}. Reset both in each test.
   */
  public static final class FakeInviteHandler implements DirectNotificationHandler {

    private volatile boolean enabled;
    private volatile boolean throwOnSupports;

    public void enable(boolean enabled) {
      this.enabled = enabled;
    }

    public void throwOnSupports(boolean throwOnSupports) {
      this.throwOnSupports = throwOnSupports;
    }

    public void reset() {
      enabled = false;
      throwOnSupports = false;
    }

    @Override
    public boolean supports(DomainEvent event) {
      if (throwOnSupports && event instanceof InviteCreated) {
        throw new IllegalStateException("handler failed");
      }
      return enabled && event instanceof InviteCreated;
    }

    @Override
    public void send(DomainEvent event) {
      // Not reached by the dispatcher tests: they read the job off notifications.deliver.
    }
  }

  /** Stops a registered listener container. Does nothing when no container has that id. */
  public static void stopListenerIfPresent(RabbitListenerEndpointRegistry registry, String id) {
    var container = registry.getListenerContainer(id);
    if (container != null) {
      container.stop();
    }
  }

  /** Starts a registered listener container. Does nothing when no container has that id. */
  public static void startListenerIfPresent(RabbitListenerEndpointRegistry registry, String id) {
    var container = registry.getListenerContainer(id);
    if (container != null) {
      container.start();
    }
  }

  /** Removes every ready message from each queue. */
  public static void purgeQueues(RabbitTemplate rabbit, List<String> queues) {
    rabbit.execute(channel -> {
      for (String queue : queues) {
        channel.queuePurge(queue);
      }
      return null;
    });
  }

  /** A clock the test moves by hand. Only FeatureFlags reads it. */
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
