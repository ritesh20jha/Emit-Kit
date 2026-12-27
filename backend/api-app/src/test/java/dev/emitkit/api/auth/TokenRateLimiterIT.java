package dev.emitkit.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.github.dockerjava.api.DockerClient;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * The token limiter against a real Redis. Each test takes its own token, so the buckets do not
 * share state.
 */
@Testcontainers
class TokenRateLimiterIT {

  private static final DockerImageName REDIS_IMAGE = DockerImageName.parse("redis:8.10.3-alpine");
  private static final int REDIS_PORT = 6379;

  @Container
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(REDIS_IMAGE).withExposedPorts(REDIS_PORT);

  /**
   * A drained bucket answers with a wait. The sixty drains are direct calls to the limiter, so no
   * HTTP request is involved, and the 61st check follows within milliseconds. A refill needs a
   * whole second, so the 61st check sees an empty bucket.
   */
  @Test
  void aDrainedBucket_rejectsTheNextCheckWithAWaitOfAtMostOneSecond() {
    try (AnnotationConfigApplicationContext context =
        LimiterTestContext.at(REDIS.getHost(), REDIS.getMappedPort(REDIS_PORT))) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);
      String token = "01TOKENIT000DRAINEDBUCKET";

      for (long i = 0; i < TokenRateLimiter.CAPACITY; i++) {
        assertThat(limiter.tryConsume(token)).isEmpty();
      }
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
        LimiterTestContext.at(REDIS.getHost(), REDIS.getMappedPort(REDIS_PORT))) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);
      String token = "01TOKENIT000PAUSEDREDIS00";
      List<ILoggingEvent> answered =
          LimiterTestContext.capture(() -> assertThat(limiter.tryConsume(token)).isEmpty());
      assertThat(answered).isEmpty();

      DockerClient docker = DockerClientFactory.instance().client();
      docker.pauseContainerCmd(REDIS.getContainerId()).exec();
      try {
        long started = System.nanoTime();
        List<ILoggingEvent> paused =
            LimiterTestContext.capture(() -> assertThat(limiter.tryConsume(token)).isEmpty());

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        assertThat(paused).hasSize(1);
      } finally {
        docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
      }
    }
  }

  /**
   * The first connection fails because nothing listens on the port. The client is not left broken:
   * once a Redis is listening there, the next checks connect, and the limit applies.
   */
  @Test
  void aFailedFirstConnection_isRetried_andTheLimitAppliesOnceRedisIsUp() throws Exception {
    int port = freePort();
    String token = "01TOKENIT000RETRYAFTERFAIL0";
    try (AnnotationConfigApplicationContext context = LimiterTestContext.at("127.0.0.1", port)) {
      TokenRateLimiter limiter = context.getBean(TokenRateLimiter.class);
      List<ILoggingEvent> failed =
          LimiterTestContext.capture(() -> assertThat(limiter.tryConsume(token)).isEmpty());
      assertThat(failed).hasSize(1);

      GenericContainer<?> redis = new GenericContainer<>(REDIS_IMAGE).withExposedPorts(REDIS_PORT);
      redis.setPortBindings(List.of(port + ":" + REDIS_PORT));
      redis.start();
      try {
        for (long i = 0; i < TokenRateLimiter.CAPACITY; i++) {
          assertThat(limiter.tryConsume(token)).isEmpty();
        }
        assertThat(limiter.tryConsume(token)).isPresent();
      } finally {
        redis.stop();
      }
    }
  }

  /** A port that was free a moment ago, so nothing listens on it. */
  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
