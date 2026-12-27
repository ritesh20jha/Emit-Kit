package dev.emitkit.api.auth;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * Allows each API token {@value #CAPACITY} requests a minute. The bucket holds {@value #CAPACITY}
 * tokens and refills one a second, and it lives in Redis at {@code ratelimit:token:{tokenId}}, so
 * every API instance shares it.
 *
 * <p>The limit is advisory, so it fails open: when Redis fails or does not answer in time, the
 * request is allowed and a WARNING is logged. The log names the token id, never the token.
 */
@Component
public class TokenRateLimiter {

  static final long CAPACITY = 60;

  private static final Logger LOG = LoggerFactory.getLogger(TokenRateLimiter.class);
  private static final String KEY_PREFIX = "ratelimit:token:";
  private static final BucketConfiguration CONFIGURATION =
      BucketConfiguration.builder()
          .addLimit(bandwidth ->
              bandwidth.capacity(CAPACITY).refillGreedy(CAPACITY, Duration.ofMinutes(1)))
          .build();

  private final ProxyManager<byte[]> proxies;

  /**
   * @param proxies the Redis-backed proxy manager; lazy, so no connection is made until the first
   *     check, and a failed connection is retried on the next one
   */
  public TokenRateLimiter(@Lazy ProxyManager<byte[]> proxies) {
    this.proxies = proxies;
  }

  /**
   * Takes one request from the token's bucket.
   *
   * @return empty when the request may proceed, or the time until the bucket has a token again.
   *     Empty also when Redis fails, so a Redis outage never rejects a request.
   */
  public Optional<Duration> tryConsume(String tokenId) {
    try {
      BucketProxy bucket =
          proxies.getProxy((KEY_PREFIX + tokenId).getBytes(UTF_8), () -> CONFIGURATION);
      ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
      if (probe.isConsumed()) {
        return Optional.empty();
      }
      return Optional.of(Duration.ofNanos(probe.getNanosToWaitForRefill()));
    } catch (RuntimeException e) {
      LOG.warn(
          "Token rate limit not checked for token {}; Redis failed, request allowed", tokenId, e);
      return Optional.empty();
    }
  }
}
