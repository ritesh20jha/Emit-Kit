package dev.emitkit.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Wiring and helpers shared by the rate limiter tests. */
final class LimiterTestSupport {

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
   * Takes the bucket's sixty tokens straight through the limiter, then checks that the next take is
   * refused. A take that failed open returns empty too, so the drain also requires that no WARNING
   * was logged, and the refusal can only come from Redis answering. A drain that silently failed
   * open therefore fails the test that called it.
   */
  static void drainBucket(TokenRateLimiter limiter, String tokenId) {
    List<ILoggingEvent> logs =
        capture(() -> {
          for (int i = 0; i < 60; i++) {
            assertThat(limiter.tryConsume(tokenId)).isEmpty();
          }
        });
    assertThat(logs).isEmpty();
    assertThat(limiter.tryConsume(tokenId)).isPresent();
  }
}
