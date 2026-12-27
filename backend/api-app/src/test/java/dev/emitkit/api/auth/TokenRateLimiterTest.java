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
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * The token limiter with a mocked proxy manager, and with a Lettuce client aimed at a port that
 * nothing answers on. The container-backed cases are in {@link TokenRateLimiterIT}.
 */
class TokenRateLimiterTest {

  private static final String TOKEN = "01TOKENLIMITERTEST0000001";

  @Test
  void backendFailure_failsOpen() {
    ProxyManager<byte[]> proxies = proxyManager();
    when(proxies.getProxy(any(), any())).thenThrow(new IllegalStateException("backend down"));
    TokenRateLimiter limiter = new TokenRateLimiter(proxies);

    List<ILoggingEvent> logs =
        LimiterTestContext.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());

    assertThat(logs)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.WARN);
          assertThat(event.getFormattedMessage()).contains(TOKEN).doesNotContain("ek_");
        });
  }

  @Test
  void aCheck_consumesExactlyOneTokenFromTheBucket() {
    BucketProxy bucket = mock(BucketProxy.class);
    when(bucket.tryConsumeAndReturnRemaining(1)).thenReturn(ConsumptionProbe.consumed(59, 0));
    ProxyManager<byte[]> proxies = proxyManager();
    when(proxies.getProxy(any(), any())).thenReturn(bucket);

    assertThat(new TokenRateLimiter(proxies).tryConsume(TOKEN)).isEmpty();

    verify(bucket).tryConsumeAndReturnRemaining(1);
  }

  @Test
  void aDrainedBucket_returnsTheWaitFromTheProbe() {
    BucketProxy bucket = mock(BucketProxy.class);
    when(bucket.tryConsumeAndReturnRemaining(1))
        .thenReturn(ConsumptionProbe.rejected(0, 1_500_000_000L, 9_000_000_000L));
    ProxyManager<byte[]> proxies = proxyManager();
    when(proxies.getProxy(any(), any())).thenReturn(bucket);

    assertThat(new TokenRateLimiter(proxies).tryConsume(TOKEN)).contains(Duration.ofMillis(1500));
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

    new TokenRateLimiter(proxies).tryConsume(TOKEN);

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
        LimiterTestContext.at("127.0.0.1", closedPort)) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);

      List<ILoggingEvent> logs =
          LimiterTestContext.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());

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
            LimiterTestContext.at("127.0.0.1", redis.port())) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);
      assertThat(redis.connections()).isZero();

      long started = System.nanoTime();
      List<ILoggingEvent> logs =
          LimiterTestContext.capture(() -> assertThat(limiter.tryConsume(TOKEN)).isEmpty());

      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
      assertThat(logs).hasSize(1);
      assertThat(redis.awaitConnection()).isTrue();
    }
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

    /** Waits up to a second for the acceptor to see a connection. */
    boolean awaitConnection() throws InterruptedException {
      long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
      while (accepted.isEmpty() && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      return !accepted.isEmpty();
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
