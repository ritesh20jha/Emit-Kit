package dev.emitkit.api.auth;

import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import java.time.Duration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * The Redis client behind the token rate limit. Both beans are lazy: nothing connects while the
 * context starts, so the app boots when Redis is down. The first rate-limit check connects, and a
 * failed connection is retried on the next check (see {@link TokenRateLimiter}).
 */
@Configuration(proxyBeanMethods = false)
public class Bucket4jConfig {

  /**
   * Bounds every Redis call. Lettuce's own timeout does not cover bucket4j's async calls, so
   * bucket4j gets the same bound as a request timeout.
   */
  static final Duration REDIS_TIMEOUT = Duration.ofSeconds(1);

  /** A bucket untouched for this long is dropped from Redis; by then it would be full again. */
  private static final Duration BUCKET_EXPIRY = Duration.ofMinutes(2);

  @Bean(destroyMethod = "shutdown")
  @Lazy
  RedisClient tokenRedisClient(DataRedisConnectionDetails details) {
    DataRedisConnectionDetails.Standalone standalone = details.getStandalone();
    RedisURI.Builder uri =
        RedisURI.builder()
            .withHost(standalone.getHost())
            .withPort(standalone.getPort())
            .withDatabase(standalone.getDatabase())
            .withTimeout(REDIS_TIMEOUT);
    if (details.getPassword() != null) {
      if (details.getUsername() != null) {
        uri.withAuthentication(details.getUsername(), details.getPassword());
      } else {
        uri.withPassword(details.getPassword());
      }
    }
    if (details.getSslBundle() != null) {
      uri.withSsl(true);
    }
    return RedisClient.create(uri.build());
  }

  @Bean
  @Lazy
  LettuceBasedProxyManager<byte[]> tokenProxyManager(RedisClient tokenRedisClient) {
    return Bucket4jLettuce.casBasedBuilder(tokenRedisClient)
        .expirationAfterWrite(
            ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(BUCKET_EXPIRY))
        .requestTimeout(REDIS_TIMEOUT)
        .build();
  }
}
