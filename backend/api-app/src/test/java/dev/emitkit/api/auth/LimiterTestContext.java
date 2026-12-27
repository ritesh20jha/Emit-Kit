package dev.emitkit.api.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * A bare context with only the limiter's beans, so the lazy Redis wiring is the real one. Nothing
 * else (no database, no web) starts, and the Redis at {@code host:port} is not touched until the
 * first check.
 */
final class LimiterTestContext {

  private LimiterTestContext() {}

  static AnnotationConfigApplicationContext at(String host, int port) {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    context.register(Bucket4jConfig.class, TokenRateLimiter.class);
    context.registerBean(DataRedisConnectionDetails.class, () -> details(host, port));
    context.refresh();
    return context;
  }

  /** Captures what the limiter logs while {@code action} runs. */
  static List<ILoggingEvent> capture(Runnable action) {
    Logger logger = (Logger) LoggerFactory.getLogger(TokenRateLimiter.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      action.run();
    } finally {
      logger.detachAppender(appender);
    }
    return appender.list;
  }

  private static DataRedisConnectionDetails details(String host, int port) {
    return new DataRedisConnectionDetails() {
      @Override
      public DataRedisConnectionDetails.Standalone getStandalone() {
        return DataRedisConnectionDetails.Standalone.of(host, port);
      }
    };
  }
}
