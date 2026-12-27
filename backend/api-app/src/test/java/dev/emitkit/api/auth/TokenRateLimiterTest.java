package dev.emitkit.api.auth;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.lettuce.core.RedisClient;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * The token limiter with a mocked proxy manager, and with a Lettuce client aimed at a port that
 * nothing answers on. The container-backed cases are in {@link TokenRateLimiterIT}.
 */
class TokenRateLimiterTest {

  private static final String TOKEN = "01TOKENLIMITERTEST0000001";
  private static final Duration RECONNECT_WAIT = TokenRateLimiter.RECONNECT_WAIT;

  @Test
  void failedConnect_logsTheRootCause() {
    IllegalStateException refused = new IllegalStateException("WRONGPASS invalid password");
    TokenRateLimiter limiter =
        new TokenRateLimiter(
            () -> {
              throw new IllegalStateException("Unable to connect", refused);
            },
            () -> 0L);

    List<ILoggingEvent> logs =
        LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());

    assertThat(logs)
        .singleElement()
        .satisfies(event ->
            assertThat(event.getFormattedMessage())
                .contains("Unable to connect")
                .contains("WRONGPASS invalid password"));
  }

  @Test
  void backendFailure_failsOpen() {
    ProxyManager<byte[]> proxies = proxyManager();
    when(proxies.getProxy(any(), any())).thenThrow(new IllegalStateException("backend down"));
    TokenRateLimiter limiter = limiterWith(proxies);

    List<ILoggingEvent> logs =
        LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());

    assertThat(logs)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.WARN);
          assertThat(event.getFormattedMessage())
              .contains(TOKEN)
              .contains("IllegalStateException: backend down")
              .doesNotContain("ek_");
          assertThat(event.getThrowableProxy()).isNull();
        });
  }

  @Test
  void aCheck_consumesExactlyOneTokenFromTheBucket() {
    BucketProxy bucket = mock(BucketProxy.class);
    when(bucket.tryConsumeAndReturnRemaining(1)).thenReturn(ConsumptionProbe.consumed(59, 0));
    ProxyManager<byte[]> proxies = proxyManager();
    when(proxies.getProxy(any(), any())).thenReturn(bucket);

    assertThat(limiterWith(proxies).tryConsume(TOKEN)).isEmpty();

    verify(bucket).tryConsumeAndReturnRemaining(1);
  }

  @Test
  void aDrainedBucket_returnsTheWaitFromTheProbe() {
    BucketProxy bucket = mock(BucketProxy.class);
    when(bucket.tryConsumeAndReturnRemaining(1))
        .thenReturn(ConsumptionProbe.rejected(0, 1_500_000_000L, 9_000_000_000L));
    ProxyManager<byte[]> proxies = proxyManager();
    when(proxies.getProxy(any(), any())).thenReturn(bucket);

    assertThat(limiterWith(proxies).tryConsume(TOKEN)).contains(Duration.ofMillis(1500));
  }

  /**
   * Twenty checks arrive together while Redis accepts connections and never answers. The first one
   * waits out its connect timeout; the others must not queue behind it, so every check fails open
   * within three seconds, at least nineteen of the twenty within half a second, and only the
   * connecting one logs.
   */
  @Test
  void concurrentChecks_againstASilentRedis_allFailOpenWithinThreeSeconds() throws Exception {
    int callers = 20;
    CountDownLatch go = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(callers);
    try (SilentRedis redis = new SilentRedis();
        AnnotationConfigApplicationContext context =
            LimiterTestSupport.at("127.0.0.1", redis.port())) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);
      List<Future<Check>> checks = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        checks.add(
            pool.submit(() -> {
              go.await();
              long started = System.nanoTime();
              Optional<Duration> result = limiter.tryConsume(TOKEN);
              return new Check(result, Duration.ofNanos(System.nanoTime() - started));
            }));
      }

      List<Check> results = new ArrayList<>();
      List<ILoggingEvent> logs =
          LimiterTestSupport.capture(() -> {
            go.countDown();
            for (Future<Check> check : checks) {
              results.add(get(check));
            }
          });

      assertThat(results)
          .hasSize(callers)
          .allSatisfy(check -> {
            assertThat(check.result()).isEmpty();
            assertThat(check.elapsed()).isLessThan(Duration.ofSeconds(3));
          });
      long prompt =
          results.stream()
              .filter(check -> check.elapsed().compareTo(Duration.ofMillis(500)) < 0)
              .count();
      assertThat(prompt).isGreaterThanOrEqualTo(19);
      assertThat(logs).hasSize(1);
    } finally {
      pool.shutdownNow();
    }
  }

  /** One check's outcome and how long the caller waited for it. */
  private record Check(Optional<Duration> result, Duration elapsed) {}

  private static Check get(Future<Check> future) {
    try {
      return future.get(30, TimeUnit.SECONDS);
    } catch (InterruptedException | ExecutionException | TimeoutException e) {
      throw new IllegalStateException("check did not finish", e);
    }
  }

  /**
   * After a failed connect, the calls inside the five-second wait fail open at once, log nothing
   * and do not connect again. Once the wait is over, the next check connects once more.
   */
  @Test
  void afterAFailedConnect_callsInTheWaitFailOpenAtOnce_withoutConnectingAgain() throws Exception {
    try (SilentRedis redis = new SilentRedis()) {
      RedisClient client =
          Bucket4jConfig.redisClient(LimiterTestSupport.details("127.0.0.1", redis.port()));
      AtomicLong nanos = new AtomicLong();
      TokenRateLimiter limiter =
          new TokenRateLimiter(() -> Bucket4jConfig.proxyManager(client), nanos::get);
      try {
        List<ILoggingEvent> failed =
            LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());
        assertThat(failed).hasSize(1);
        assertThat(redis.awaitConnections(1)).isTrue();

        long started = System.nanoTime();
        List<ILoggingEvent> inWait =
            LimiterTestSupport.capture(() -> {
              for (int i = 0; i < 20; i++) {
                assertThat(limiter.tryConsume(TOKEN)).isEmpty();
              }
            });
        assertThat(Duration.ofNanos(System.nanoTime() - started))
            .isLessThan(Duration.ofMillis(500));
        assertThat(inWait).isEmpty();
        assertThat(redis.connections()).isEqualTo(1);

        nanos.set(RECONNECT_WAIT.toNanos());
        List<ILoggingEvent> retried =
            LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());
        assertThat(retried).hasSize(1);
        assertThat(redis.awaitConnections(2)).isTrue();
      } finally {
        client.shutdown();
      }
    }
  }

  /**
   * After the wait, the next check connects again and the limit applies on that connection. The
   * first connector call fails, the second returns a working proxy manager.
   */
  @Test
  void afterTheWait_theNextCheckConnectsAgain_andLimitingWorks() {
    AtomicInteger connects = new AtomicInteger();
    ProxyManager<byte[]> healthy = proxyManager();
    BucketProxy bucket = mock(BucketProxy.class);
    when(bucket.tryConsumeAndReturnRemaining(1))
        .thenReturn(ConsumptionProbe.rejected(0, 1_500_000_000L, 9_000_000_000L));
    when(healthy.getProxy(any(), any())).thenReturn(bucket);
    AtomicLong nanos = new AtomicLong();
    TokenRateLimiter limiter =
        new TokenRateLimiter(
            () -> {
              if (connects.incrementAndGet() == 1) {
                throw new IllegalStateException("Redis down");
              }
              return healthy;
            },
            nanos::get);

    List<ILoggingEvent> first =
        LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());
    assertThat(first).hasSize(1);
    nanos.set(RECONNECT_WAIT.toNanos() - 1);
    assertThat(limiter.tryConsume(TOKEN)).isEmpty();
    assertThat(connects).hasValue(1);

    nanos.set(RECONNECT_WAIT.toNanos());
    assertThat(limiter.tryConsume(TOKEN)).contains(Duration.ofMillis(1500));
    assertThat(connects).hasValue(2);
  }

  /** Retry-After is whole seconds, rounded up, and never below one. */
  @Test
  void retryAfter_isWholeSecondsRoundedUpAndAtLeastOne() {
    assertThat(BearerTokenFilter.retryAfterSeconds(Duration.ZERO)).isEqualTo(1);
    assertThat(BearerTokenFilter.retryAfterSeconds(Duration.ofMillis(1))).isEqualTo(1);
    assertThat(BearerTokenFilter.retryAfterSeconds(Duration.ofMillis(1500))).isEqualTo(2);
    assertThat(BearerTokenFilter.retryAfterSeconds(Duration.ofSeconds(60))).isEqualTo(60);
  }

  @Test
  void theBucketKey_isTheTokenIdUnderTheTokenPrefix() {
    BucketProxy bucket = mock(BucketProxy.class);
    when(bucket.tryConsumeAndReturnRemaining(1)).thenReturn(ConsumptionProbe.consumed(59, 0));
    ProxyManager<byte[]> proxies = proxyManager();
    when(proxies.getProxy(any(), any())).thenReturn(bucket);

    limiterWith(proxies).tryConsume(TOKEN);

    ArgumentCaptor<byte[]> key = ArgumentCaptor.forClass(byte[].class);
    verify(proxies).getProxy(key.capture(), any());
    assertThat(new String(key.getValue(), UTF_8)).isEqualTo("ratelimit:token:" + TOKEN);
  }

  @Test
  void redisNotListening_startsWithoutConnecting_andFailsOpenOnTheFirstCheck() throws IOException {
    int closedPort;
    try (ServerSocket probe = new ServerSocket(0)) {
      closedPort = probe.getLocalPort();
    }

    try (AnnotationConfigApplicationContext context =
        LimiterTestSupport.at("127.0.0.1", closedPort)) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);

      List<ILoggingEvent> logs =
          LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());

      assertThat(logs).hasSize(1);
    }
  }

  /**
   * A Redis that accepts connections and never answers: Lettuce's connect and command timeouts must
   * bound the wait, so the check fails open within a few seconds.
   */
  @Test
  void redisThatNeverAnswers_failsOpenWithinTheTimeout_andOnlyConnectsOnFirstCheck()
      throws IOException, InterruptedException {
    try (SilentRedis redis = new SilentRedis();
        AnnotationConfigApplicationContext context =
            LimiterTestSupport.at("127.0.0.1", redis.port())) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);
      assertThat(redis.connections()).isZero();

      long started = System.nanoTime();
      List<ILoggingEvent> logs =
          LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());

      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
      assertThat(logs).hasSize(1);
      assertThat(redis.awaitConnections(1)).isTrue();
    }
  }

  /** A limiter whose connector hands back {@code proxies}, with the real clock. */
  private static TokenRateLimiter limiterWith(ProxyManager<byte[]> proxies) {
    return new TokenRateLimiter(() -> proxies, System::nanoTime);
  }

  private static ProxyManager<byte[]> proxyManager() {
    @SuppressWarnings("unchecked")
    ProxyManager<byte[]> proxies = mock(ProxyManager.class);
    return proxies;
  }

  /** Accepts TCP connections and never sends a byte. */
  private static final class SilentRedis implements AutoCloseable {

    private final ServerSocket server;
    private final List<Socket> accepted = new CopyOnWriteArrayList<>();

    SilentRedis() throws IOException {
      server = new ServerSocket(0);
      Thread.ofPlatform()
          .daemon()
          .start(() -> {
            while (!server.isClosed()) {
              try {
                accepted.add(server.accept());
              } catch (IOException closed) {
                return;
              }
            }
          });
    }

    int port() {
      return server.getLocalPort();
    }

    int connections() {
      return accepted.size();
    }

    /** Waits up to a second for the acceptor to have seen {@code count} connections. */
    boolean awaitConnections(int count) throws InterruptedException {
      long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
      while (accepted.size() < count && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      return accepted.size() >= count;
    }

    @Override
    public void close() throws IOException {
      server.close();
      for (Socket socket : accepted) {
        socket.close();
      }
    }
  }
}
