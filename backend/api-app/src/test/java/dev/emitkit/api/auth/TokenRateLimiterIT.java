package dev.emitkit.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.github.dockerjava.api.DockerClient;
import io.lettuce.core.RedisClient;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * The token limiter against a real Redis. Each test takes its own token, so the buckets do not
 * share state. The wait after a failed connect is driven by a fake clock, so no test sleeps for it.
 */
@Testcontainers
class TokenRateLimiterIT {

  private static final DockerImageName REDIS_IMAGE = DockerImageName.parse("redis:8.10.3-alpine");
  private static final int REDIS_PORT = 6379;

  @Container
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(REDIS_IMAGE).withExposedPorts(REDIS_PORT);

  /**
   * A drained bucket answers with a wait. The sixty drains and the refused take go straight to the
   * limiter, so the next take follows within milliseconds, while a refill needs a whole second.
   */
  @Test
  void aDrainedBucket_rejectsTheNextCheckWithAWaitOfAtMostOneSecond() {
    try (AnnotationConfigApplicationContext context =
        LimiterTestSupport.at(REDIS.getHost(), REDIS.getMappedPort(REDIS_PORT))) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);
      String token = "01TOKENIT000DRAINEDBUCKET";

      LimiterTestSupport.drainBucket(limiter, token);
      Optional<Duration> wait = limiter.tryConsume(token);

      assertThat(wait).isPresent();
      assertThat(wait.get()).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(1));
    }
  }

  /**
   * Redis answers one call, then the container is paused: it holds the socket but never replies.
   * The check must give up within three seconds and allow the request, with one WARNING.
   */
  @Test
  void redisStopsAnswering_checkFailsOpenWithinThreeSeconds() throws Exception {
    try (AnnotationConfigApplicationContext context =
        LimiterTestSupport.at(REDIS.getHost(), REDIS.getMappedPort(REDIS_PORT))) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);
      String token = "01TOKENIT000PAUSEDREDIS00";
      List<ILoggingEvent> answered =
          LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(token)).isEmpty());
      assertThat(answered).isEmpty();

      DockerClient docker = DockerClientFactory.instance().client();
      docker.pauseContainerCmd(REDIS.getContainerId()).exec();
      try {
        long started = System.nanoTime();
        List<ILoggingEvent> paused =
            LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(token)).isEmpty());

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        assertThat(paused).hasSize(1);
      } finally {
        docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
      }
    }
  }

  /**
   * The first connection fails because nothing listens on the port. Once the five-second wait is
   * over and a Redis listens there, the next check connects, and the limit applies.
   */
  @Test
  void aFailedFirstConnection_isRetriedAfterTheWait_andTheLimitAppliesOnceRedisIsUp()
      throws Exception {
    int port = freePort();
    AtomicLong clock = new AtomicLong();
    String token = "01TOKENIT000RETRYAFTERFAIL0";
    RedisClient client = Bucket4jConfig.redisClient(LimiterTestSupport.details("127.0.0.1", port));
    try {
      TokenRateLimiter limiter =
          new TokenRateLimiter(() -> Bucket4jConfig.proxyManager(client), clock::get);
      List<ILoggingEvent> failed =
          LimiterTestSupport.capture(() -> assertThat(limiter.tryConsume(token)).isEmpty());
      assertThat(failed).hasSize(1);

      GenericContainer<?> redis = new GenericContainer<>(REDIS_IMAGE).withExposedPorts(REDIS_PORT);
      redis.setPortBindings(List.of(port + ":" + REDIS_PORT));
      redis.start();
      try {
        clock.set(Duration.ofSeconds(5).toNanos());
        LimiterTestSupport.drainBucket(limiter, token);
      } finally {
        redis.stop();
      }
    } finally {
      client.shutdown();
    }
  }

  /** A port that was free a moment ago, so nothing listens on it. */
  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
