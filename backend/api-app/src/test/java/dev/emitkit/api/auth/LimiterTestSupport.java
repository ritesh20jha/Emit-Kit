package dev.emitkit.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Wiring and helpers shared by the rate limiter tests. */
final class LimiterTestSupport {

  /** Far above the capacity, so a limiter that never refuses fails the drain. */
  private static final int MAX_TAKES = 200;

  private LimiterTestSupport() {}

  /**
   * A bare context with only the limiter's beans, so the real Redis wiring is used. Nothing else
   * (no database, no web) starts, and the Redis at {@code host:port} is not touched at startup.
   */
  static AnnotationConfigApplicationContext at(String host, int port) {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    context.register(Bucket4jConfig.class, TokenRateLimiter.class);
    context.registerBean(DataRedisConnectionDetails.class, () -> details(host, port));
    context.refresh();
    return context;
  }

  /** Boot's connection details for a standalone Redis at {@code host:port}. */
  static DataRedisConnectionDetails details(String host, int port) {
    return new DataRedisConnectionDetails() {
      @Override
      public DataRedisConnectionDetails.Standalone getStandalone() {
        return DataRedisConnectionDetails.Standalone.of(host, port);
      }
    };
  }

  /** Something that may throw a checked exception, for {@link #capture(Class, Action)}. */
  @FunctionalInterface
  interface Action {
    void run() throws Exception;
  }

  /** Captures what the limiter logs while {@code action} runs. */
  static List<ILoggingEvent> capture(Runnable action) {
    return capture(TokenRateLimiter.class, action::run);
  }

  /** Captures what the logger of {@code source} logs while {@code action} runs. */
  static List<ILoggingEvent> capture(Class<?> source, Action action) {
    Logger logger = (Logger) LoggerFactory.getLogger(source);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      action.run();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    } finally {
      logger.detachAppender(appender);
    }
    return appender.list;
  }

  /**
   * Takes from the bucket until the limiter refuses, and checks the count. A refill adds a token a
   * second, so the count may run past sixty by the whole seconds the drain took, plus one. No
   * WARNING may be logged, since a take that failed open would also return empty, and the drain
   * stops at a refusal, which only Redis can give. A drain that fails open is therefore caught.
   */
  static void drainBucket(TokenRateLimiter limiter, String tokenId) {
    AtomicInteger taken = new AtomicInteger();
    AtomicBoolean refused = new AtomicBoolean();
    long started = System.nanoTime();
    List<ILoggingEvent> logs =
        capture(() -> {
          while (taken.get() < MAX_TAKES) {
            if (limiter.tryConsume(tokenId).isPresent()) {
              refused.set(true);
              return;
            }
            taken.incrementAndGet();
          }
        });
    long elapsedSeconds = Duration.ofNanos(System.nanoTime() - started).toSeconds();

    assertThat(logs).isEmpty();
    assertThat(refused).isTrue();
    assertThat(taken.get()).isBetween(60, Math.toIntExact(60 + elapsedSeconds + 1));
  }
}
