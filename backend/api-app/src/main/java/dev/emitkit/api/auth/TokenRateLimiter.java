package dev.emitkit.api.auth;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.lettuce.core.RedisClient;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;

/**
 * Allows each API token {@value #CAPACITY} requests a minute. The bucket holds {@value #CAPACITY}
 * tokens and refills one a second, and it lives in Redis at {@code ratelimit:token:{tokenId}}, so
 * every API instance shares it.
 *
 * <p>The limit is advisory, so it fails open. A check that cannot reach Redis, or that Redis does
 * not answer in time, allows the request. The connection is made by the first check, not at
 * startup, so the app starts with Redis down.
 *
 * <p>The connection is made under a lock, and only one caller tries at a time. A caller that does
 * not get the lock allows its request at once, without a WARNING. A failed connect logs one WARNING
 * and then blocks new connect attempts for five seconds: during that wait every caller allows its
 * request at once and logs nothing. Once the connection is made, it is kept, and each failed check
 * logs one WARNING. The log names the token id, never the token.
 */
@Component
public class TokenRateLimiter {

  static final long CAPACITY = 60;

  /** How long after a failed connect before the next attempt. */
  static final Duration RECONNECT_WAIT = Duration.ofSeconds(5);

  private static final Logger LOG = LoggerFactory.getLogger(TokenRateLimiter.class);
  private static final String KEY_PREFIX = "ratelimit:token:";
  private static final BucketConfiguration CONFIGURATION =
      BucketConfiguration.builder()
          .addLimit(bandwidth ->
              bandwidth.capacity(CAPACITY).refillGreedy(CAPACITY, Duration.ofMinutes(1)))
          .build();

  private final Supplier<ProxyManager<byte[]>> connector;
  private final LongSupplier nanoTime;
  private final ReentrantLock connecting = new ReentrantLock();
  private volatile ProxyManager<byte[]> proxies;
  private volatile boolean waitingToReconnect;
  private volatile long reconnectAfterNanos;

  /** The Spring constructor. Creating the limiter opens no connection. */
  @Autowired
  public TokenRateLimiter(RedisClient redis) {
    this(() -> Bucket4jConfig.proxyManager(redis), System::nanoTime);
  }

  /**
   * @param connector connects to Redis and builds the proxy manager; throws when that fails
   * @param nanoTime the clock for the reconnect wait, a seam for tests
   */
  TokenRateLimiter(Supplier<ProxyManager<byte[]>> connector, LongSupplier nanoTime) {
    this.connector = connector;
    this.nanoTime = nanoTime;
  }

  /**
   * Takes one request from the token's bucket.
   *
   * @return empty when the request may proceed, or the time until the bucket has a token again.
   *     Empty also when Redis cannot be reached, so a Redis outage never rejects a request.
   */
  public Optional<Duration> tryConsume(String tokenId) {
    ProxyManager<byte[]> manager = proxies;
    if (manager == null) {
      manager = connect();
      if (manager == null) {
        return Optional.empty();
      }
    }
    try {
      BucketProxy bucket =
          manager.getProxy((KEY_PREFIX + tokenId).getBytes(UTF_8), () -> CONFIGURATION);
      ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
      if (probe.isConsumed()) {
        return Optional.empty();
      }
      return Optional.of(Duration.ofNanos(probe.getNanosToWaitForRefill()));
    } catch (RuntimeException e) {
      LOG.warn(
          "Token rate limit not checked for token {}; Redis failed ({}), request allowed",
          tokenId,
          describe(e));
      return Optional.empty();
    }
  }

  /**
   * Makes the connection if no other caller is making it and the reconnect wait is over. Returns
   * null, without waiting, when the caller should allow its request instead.
   */
  private ProxyManager<byte[]> connect() {
    if (inReconnectWait() || !connecting.tryLock()) {
      return null;
    }
    try {
      // Another caller may have connected, or failed, between the first check and the lock.
      if (proxies != null) {
        return proxies;
      }
      if (inReconnectWait()) {
        return null;
      }
      ProxyManager<byte[]> manager = connector.get();
      proxies = manager;
      return manager;
    } catch (RuntimeException e) {
      waitingToReconnect = true;
      reconnectAfterNanos = nanoTime.getAsLong() + RECONNECT_WAIT.toNanos();
      LOG.warn(
          "Token rate limit not checked; Redis connection failed ({}), requests allowed",
          describe(e));
      return null;
    } finally {
      connecting.unlock();
    }
  }

  /**
   * The exception and its root cause, which holds the reason for a refused login. The stack trace
   * is not logged: during an outage it would repeat on every request.
   */
  private static String describe(RuntimeException e) {
    Throwable root = NestedExceptionUtils.getRootCause(e);
    return root == null ? e.toString() : e + "; caused by " + root;
  }

  private boolean inReconnectWait() {
    return waitingToReconnect && nanoTime.getAsLong() - reconnectAfterNanos < 0;
  }
}
