package dev.emitkit.worker.notify;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.NotificationChannelKind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Shared support for the NTF-04 worker tests. Import {@link Config} into a {@code @SpringBootTest},
 * then autowire {@link FlagSwitch}, {@link FakeInviteHandler} and {@link ScriptedSender}. The
 * static helpers stop, start and purge listeners and queues by name, so a later test can stop the
 * deliverer before it reads {@code notifications.deliver} directly. A listener id that is not
 * registered is skipped, so the same helper works before the deliverer exists.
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

    /** Kind SLACK has no production sender yet (NTF-05), so tests script its results here. */
    @Bean
    ScriptedSender scriptedSender() {
      return new ScriptedSender();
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
   * {@link InviteCreated} only while {@link #enable} is on, counts its sends, and fails them on
   * request: {@link #failOnce} for the next send, {@link #failAlways} for every send until reset.
   */
  public static final class FakeInviteHandler implements DirectNotificationHandler {

    private final AtomicInteger sends = new AtomicInteger();
    private final Queue<RuntimeException> once = new ConcurrentLinkedQueue<>();
    private volatile boolean enabled;
    private volatile boolean throwOnSupports;
    private volatile RuntimeException always;

    public void enable(boolean enabled) {
      this.enabled = enabled;
    }

    public void throwOnSupports(boolean throwOnSupports) {
      this.throwOnSupports = throwOnSupports;
    }

    public void failOnce(RuntimeException failure) {
      once.add(failure);
    }

    public void failAlways(RuntimeException failure) {
      always = failure;
    }

    /** The number of calls to {@link #send}, failed or not. */
    public int sendCount() {
      return sends.get();
    }

    public void reset() {
      enabled = false;
      throwOnSupports = false;
      once.clear();
      always = null;
      sends.set(0);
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
      sends.incrementAndGet();
      RuntimeException failure = once.poll();
      if (failure == null) {
        failure = always;
      }
      if (failure != null) {
        throw failure;
      }
    }
  }

  /**
   * A SLACK sender whose results the test scripts. Every call is recorded with the message, the
   * target and the recipients it was given. With nothing scripted it returns normally.
   */
  public static final class ScriptedSender implements NotificationSender {

    /** One call to {@link #send}. */
    public record Call(NotificationMessage message, String target, List<String> recipients) {}

    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final Queue<RuntimeException> once = new ConcurrentLinkedQueue<>();
    private volatile RuntimeException always;

    public void failOnce(RuntimeException failure) {
      once.add(failure);
    }

    public void failAlways(RuntimeException failure) {
      always = failure;
    }

    public List<Call> calls() {
      return List.copyOf(calls);
    }

    public void reset() {
      calls.clear();
      once.clear();
      always = null;
    }

    @Override
    public NotificationChannelKind kind() {
      return NotificationChannelKind.SLACK;
    }

    @Override
    public void send(NotificationMessage message, String target, List<String> recipients) {
      calls.add(new Call(message, target, recipients));
      RuntimeException failure = once.poll();
      if (failure == null) {
        failure = always;
      }
      if (failure != null) {
        throw failure;
      }
    }
  }

  /**
   * Everything a log line can leak, as one string: the formatted message and the class and message
   * of every throwable down the cause chain. A check for a secret must read this, not only the
   * message, because a logged exception ({@code log.error("...", e)}) carries its own text.
   */
  public static String renderedText(ILoggingEvent entry) {
    StringBuilder text = new StringBuilder(entry.getFormattedMessage());
    for (IThrowableProxy proxy = entry.getThrowableProxy();
        proxy != null;
        proxy = proxy.getCause()) {
      text.append(' ').append(proxy.getClassName()).append(' ').append(proxy.getMessage());
    }
    return text.toString();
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
