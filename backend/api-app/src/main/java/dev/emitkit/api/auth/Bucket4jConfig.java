package dev.emitkit.api.auth;

import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import java.time.Duration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The Redis client behind the token rate limit. The limiter supports a single standalone Redis,
 * which is what every EmitKit deployment uses. Sentinel and cluster settings are not detected: with
 * spring.data.redis.* properties the client uses host and port (default localhost:6379), and when
 * the connection details have no standalone Redis at all, startup stops.
 *
 * <p>When Boot has a TLS bundle for Redis, the client connects with TLS on, but the bundle's trust
 * material is not applied, so only a Redis whose certificate the JVM already trusts works.
 *
 * <p>Creating the client opens no connection, so the app starts with Redis down. The first check
 * connects (see {@link TokenRateLimiter}).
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
  RedisClient tokenRedisClient(DataRedisConnectionDetails details) {
    return redisClient(details);
  }

  /**
   * Builds the client from Boot's connection details. Creating it does not connect.
   *
   * @throws NullPointerException when the details have no standalone Redis
   */
  static RedisClient redisClient(DataRedisConnectionDetails details) {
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
    RedisClient client = RedisClient.create(uri.build());
    // Once the connection drops, a command is refused at once, so a check fails open without
    // waiting out the request timeout. Reconnecting is unchanged.
    client.setOptions(
        ClientOptions.builder()
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
            .build());
    return client;
  }

  /** Connects and builds the proxy manager. Throws when Redis cannot be reached in time. */
  static ProxyManager<byte[]> proxyManager(RedisClient client) {
    return Bucket4jLettuce.casBasedBuilder(client)
        .expirationAfterWrite(
            ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(BUCKET_EXPIRY))
        .requestTimeout(REDIS_TIMEOUT)
        .build();
  }
}
