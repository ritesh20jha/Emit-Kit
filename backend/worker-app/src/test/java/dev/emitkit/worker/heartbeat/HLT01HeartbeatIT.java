package dev.emitkit.worker.heartbeat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.worker.pipeline.CancellationRegistry;
import dev.emitkit.worker.sandbox.SandboxSlotSnapshot;
import dev.emitkit.worker.sandbox.SandboxSlots;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The worker heartbeat against a real Redis: the key, its TTL and the JSON the API side reads.
 * Contexts are built with {@link ApplicationContextRunner} and no {@code @EnableScheduling}, so the
 * background beat never runs and every beat is explicit.
 */
@Testcontainers
class HLT01HeartbeatIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final SandboxSlots FOUR_IDLE = () -> new SandboxSlotSnapshot(0, 4, 0);

  @Container
  static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:8.10.3-alpine")).withExposedPorts(6379);

  private LettuceConnectionFactory connections;
  private StringRedisTemplate redis;

  @BeforeEach
  void connect() {
    connections =
        new LettuceConnectionFactory(
            new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
    connections.afterPropertiesSet();
    redis = new StringRedisTemplate(connections);
  }

  @AfterEach
  void disconnect() {
    connections.destroy();
  }

  @Test
  void heartbeatWritesJsonWithTtl30s() {
    runner(redis, registry(), FOUR_IDLE)
        .run(ctx -> {
          String id = ctx.getBean(WorkerInstanceId.class).value();

          ctx.getBean(WorkerHeartbeat.class).beat();

          String key = "emitkit:workers:" + id;
          assertThat(redis.getExpire(key)).isBetween(1L, 30L);
          JsonNode v = readValue(key);
          assertThat(v.get("instanceId").asText()).isEqualTo(id);
          assertThat(v.get("sandboxSlotsTotal").asInt()).isEqualTo(4);
        });
  }

  @Test
  void heartbeatListsInFlightRunIds() {
    CancellationRegistry registry = registry();
    runner(redis, registry, FOUR_IDLE)
        .run(ctx -> {
          registry.begin("01JRUNA");
          registry.begin("01JRUNB");

          ctx.getBean(WorkerHeartbeat.class).beat();

          JsonNode v = readValue(keyOf(ctx));
          assertThat(v.get("inFlightRunIds"))
              .extracting(JsonNode::asText)
              .containsExactlyInAnyOrder("01JRUNA", "01JRUNB");
        });
  }

  @Test
  void heartbeatReportsSandboxSlotsAndWaiters() {
    // 4 permits, 1 held, 2 waiting.
    SandboxSlots busy = () -> new SandboxSlotSnapshot(1, 4, 2);
    runner(redis, registry(), busy)
        .run(ctx -> {
          ctx.getBean(WorkerHeartbeat.class).beat();

          JsonNode v = readValue(keyOf(ctx));
          assertThat(v.get("sandboxSlotsUsed").asInt()).isEqualTo(1);
          assertThat(v.get("sandboxSlotsTotal").asInt()).isEqualTo(4);
          assertThat(v.get("checksWaitingForSlot").asInt()).isEqualTo(2);
        });
  }

  @Test
  void releasedRun_leavesTheInFlightList() {
    CancellationRegistry registry = registry();

    registry.begin("01JRUNA");
    registry.add("01JRUNC");
    registry.begin("01JRUNB");
    registry.release("01JRUNA");

    assertThat(registry.activeRunIds()).containsExactly("01JRUNB");
  }

  @Test
  void noPipelineBean_reportsEmptyInFlightList() {
    runner(redis, null, FOUR_IDLE)
        .run(ctx -> {
          ctx.getBean(WorkerHeartbeat.class).beat();

          JsonNode v = readValue(keyOf(ctx));
          assertThat(v.get("inFlightRunIds").isArray()).isTrue();
          assertThat(v.get("inFlightRunIds")).isEmpty();
        });
  }

  @Test
  void noSandboxBean_reportsZeroSlots() {
    runner(redis, registry(), null)
        .run(ctx -> {
          ctx.getBean(WorkerHeartbeat.class).beat();

          JsonNode v = readValue(keyOf(ctx));
          assertThat(v.get("sandboxSlotsTotal").asInt()).isZero();
          assertThat(v.get("sandboxSlotsUsed").asInt()).isZero();
          assertThat(v.get("checksWaitingForSlot").asInt()).isZero();
        });
  }

  @Test
  void instanceIdIsStableForTheProcess() throws IOException {
    String hostName = InetAddress.getLocalHost().getHostName();
    runner(redis, null, null)
        .run(ctx -> {
          WorkerInstanceId id = ctx.getBean(WorkerInstanceId.class);

          assertThat(id.value()).startsWith(hostName + "-");
          ctx.getBean(WorkerHeartbeat.class).beat();
          assertThat(readValue(keyOf(ctx)).get("instanceId").asText()).isEqualTo(id.value());
          assertThat(id.value()).isEqualTo(ctx.getBean(WorkerInstanceId.class).value());
        });
  }

  @Test
  void timestampsAreIsoInstantStrings() {
    runner(redis, null, null)
        .run(ctx -> {
          ctx.getBean(WorkerHeartbeat.class).beat();

          JsonNode v = readValue(keyOf(ctx));
          assertThat(v.get("startedAt").asText())
              .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z");
          assertThat(v.get("heartbeatAt").asText())
              .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z");
        });
  }

  @Test
  void redisDownDoesNotFailTheBeat() throws IOException {
    int closedPort;
    try (ServerSocket probe = new ServerSocket(0)) {
      closedPort = probe.getLocalPort();
    }
    var broken =
        new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", closedPort));
    broken.afterPropertiesSet();
    try {
      runner(new StringRedisTemplate(broken), registry(), FOUR_IDLE)
          .run(ctx ->
              assertThatCode(() -> ctx.getBean(WorkerHeartbeat.class).beat())
                  .doesNotThrowAnyException());
    } finally {
      broken.destroy();
    }
  }

  private static CancellationRegistry registry() {
    return new CancellationRegistry(mock(GenerationRunRepository.class));
  }

  /** A context with the heartbeat and its id. A null registry or slots bean is left out. */
  private static ApplicationContextRunner runner(
      StringRedisTemplate template, CancellationRegistry registry, SandboxSlots slots) {
    ApplicationContextRunner runner =
        new ApplicationContextRunner()
            .withUserConfiguration(WorkerInstanceId.class, WorkerHeartbeat.class)
            .withBean(StringRedisTemplate.class, () -> template);
    if (registry != null) {
      // The registry is a bean only with the pipeline on, and withBean honours that condition too.
      runner =
          runner
              .withPropertyValues("emitkit.worker.pipeline.enabled=true")
              .withBean(CancellationRegistry.class, () -> registry);
    }
    if (slots != null) {
      runner = runner.withBean(SandboxSlots.class, () -> slots);
    }
    return runner;
  }

  private static String keyOf(ApplicationContext ctx) {
    return "emitkit:workers:" + ctx.getBean(WorkerInstanceId.class).value();
  }

  private JsonNode readValue(String key) {
    return JSON.readTree(redis.opsForValue().get(key));
  }
}
