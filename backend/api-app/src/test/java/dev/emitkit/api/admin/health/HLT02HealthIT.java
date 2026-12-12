package dev.emitkit.api.admin.health;

import static dev.emitkit.common.flags.FeatureFlag.OPS_HEALTH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rabbitmq.client.Channel;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.admin.health.HealthResponse.QuotaView;
import dev.emitkit.api.admin.health.HealthResponse.SandboxTotals;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.vcs.ratelimit.RateLimitStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/**
 * HLT-02: {@code GET /api/v1/admin/health} answers platform admins with the RabbitMQ queue depths,
 * the live workers, the sandbox slot totals and the five most constrained GitHub quotas. Behind
 * {@link dev.emitkit.api.admin.PlatformAdmin} and the {@code OPS_HEALTH} global flag.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({
  RedisTestConfig.class,
  PostgresTestConfig.class,
  RabbitTestConfig.class,
  FlagTestSupport.class
})
class HLT02HealthIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String HEALTH = "/api/v1/admin/health";
  private static final String WORKER_KEYS = "emitkit:workers:*";
  private static final String RATE_KEYS = "ratelimit:*";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private HealthService service;
  @Autowired private StringRedisTemplate redis;
  @Autowired private RateLimitStore rateLimits;
  @Autowired private RabbitTemplate rabbit;
  @Autowired private AmqpAdmin rabbitAdmin;
  @Autowired private ConnectionFactory connectionFactory;

  /** Only the slow-broker test changes it; Mockito resets the spy after every test. */
  @MockitoSpyBean private QueueStatsReader queueReader;

  /** Holds the slow broker read until the test ends, so no pool thread outlives the test. */
  private final CountDownLatch release = new CountDownLatch(1);

  private User caller;
  private User admin;
  private Channel consumerChannel;
  private String consumerTag;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(OPS_HEALTH, true);

    users.deleteAll();
    caller =
        users.save(new User(null, 1, "caller", "Caller", null, "https://avatars.example.com/u/1"));
    admin = users.save(new User(null, 2, "ops", "Ops", null, "https://avatars.example.com/u/2"));
    // The app never writes this column; the runbook sets it by hand, so the test does too.
    jdbc.sql("UPDATE users SET is_platform_admin = true WHERE id = :id")
        .param("id", admin.getId())
        .update();

    redis.delete(redis.keys(WORKER_KEYS));
    redis.delete(redis.keys(RATE_KEYS));
    dropRetryAndDeadLetterQueues();
  }

  @AfterEach
  void tearDown() throws Exception {
    release.countDown();
    stopConsumer();
    dropRetryAndDeadLetterQueues();
  }

  @Test
  void health_returnsRabbitQueuesWorkersSandboxAndQuota() throws Exception {
    declareRetryAndDeadLetterQueues();
    attachConsumer(Queues.JOBS_QUEUE);
    for (int i = 0; i < 3; i++) {
      rabbit.convertAndSend("", Queues.DLQ, "dead-job-" + i);
    }
    writeHeartbeat("w1", 1, 4, 0);
    rateLimits.record("octocat", 412, futureReset());

    mvc.perform(get(HEALTH).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.rabbitmq.available").value(true))
        .andExpect(jsonPath("$.rabbitmq.queues[0].name").value("generation.jobs"))
        .andExpect(jsonPath("$.rabbitmq.queues[0].consumers").value(1))
        .andExpect(jsonPath("$.rabbitmq.queues[4].messages").value(3))
        .andExpect(jsonPath("$.workers[0].instanceId").value("w1"))
        .andExpect(jsonPath("$.sandbox.total").value(4))
        .andExpect(jsonPath("$.github[0].remaining").value(412));
  }

  @Test
  void health_nonAdmin_returns404() throws Exception {
    mvc.perform(get(HEALTH).with(signedInAs(caller))).andExpect(status().isNotFound());
  }

  @Test
  void health_anonymous_returns401() throws Exception {
    mvc.perform(get(HEALTH))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void rabbitSlow_sectionUnavailableWithin4Seconds() throws Exception {
    // The broker call blocks until the test ends, well past the 2 s cut-off; the workers
    // section must still answer.
    doAnswer(
            invocation -> {
              release.await();
              return invocation.callRealMethod();
            })
        .when(queueReader)
        .read(anyString());
    writeHeartbeat("w1", 1, 4, 0);

    long started = System.nanoTime();
    mvc.perform(get(HEALTH).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.rabbitmq.available").value(false))
        .andExpect(jsonPath("$.rabbitmq.queues").isEmpty())
        .andExpect(jsonPath("$.workers[0].instanceId").value("w1"));
    Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
    assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofSeconds(2));
    assertThat(elapsed).isLessThan(Duration.ofSeconds(4));
  }

  @Test
  void health_flagOff_returns404_forAdmin() throws Exception {
    flags.set(OPS_HEALTH, false);

    mvc.perform(get(HEALTH).with(signedInAs(admin))).andExpect(status().isNotFound());
  }

  @Test
  void rabbitDown_marksSectionUnavailable_andKeepsWorkers() throws Exception {
    // No retry queues or DLQ: passive declare fails, so the section is unavailable.
    writeHeartbeat("w1", 1, 4, 0);

    mvc.perform(get(HEALTH).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.rabbitmq.available").value(false))
        .andExpect(jsonPath("$.rabbitmq.queues").isEmpty())
        .andExpect(jsonPath("$.workers[0].instanceId").value("w1"));
  }

  @Test
  void github_showsFiveMostConstrained() {
    for (int i = 0; i < 7; i++) {
      rateLimits.record("user" + i, 900 - 100 * i, futureReset());
    }

    assertThat(service.health().github())
        .extracting(QuotaView::remaining)
        .containsExactly(300, 400, 500, 600, 700);
  }

  @Test
  void sandboxTotals_sumWorkers() {
    writeHeartbeat("w1", 1, 4, 0);
    writeHeartbeat("w2", 3, 4, 2);

    assertThat(service.health().sandbox()).isEqualTo(new SandboxTotals(4, 8, 2));
  }

  @Test
  void malformedHeartbeat_isSkipped() {
    redis.opsForValue().set("emitkit:workers:broken", "not json");
    redis.opsForValue().set("emitkit:workers:null", "null");
    redis.opsForValue().set("emitkit:workers:empty", "{}");

    assertThat(service.health().workers()).isEmpty();
  }

  @Test
  void workerHeartbeat_timestampsReadBackAsInstants() {
    Instant started = Instant.parse("2026-12-12T09:00:00Z");
    Instant beat = Instant.parse("2026-12-12T10:00:00Z");
    writeWorkerJson(new Heartbeat("w1", "host-1", started, beat, List.of(), 0, 4, 0));

    assertThat(service.health().workers())
        .singleElement()
        .satisfies(worker -> {
          assertThat(worker.startedAt()).isEqualTo(started);
          assertThat(worker.heartbeatAt()).isEqualTo(beat);
        });
  }

  /** The fields the worker writes; the mapper matches the worker's {@code WorkerHeartbeat}. */
  private record Heartbeat(
      String instanceId,
      String host,
      Instant startedAt,
      Instant heartbeatAt,
      List<String> inFlightRunIds,
      int sandboxSlotsUsed,
      int sandboxSlotsTotal,
      int checksWaitingForSlot) {}

  private void writeHeartbeat(String id, int used, int total, int waiting) {
    Instant now = Instant.parse("2026-12-12T10:00:00Z");
    writeWorkerJson(
        new Heartbeat(
            id, "host-" + id, now.minusSeconds(3600), now, List.of(), used, total, waiting));
  }

  private void writeWorkerJson(Heartbeat heartbeat) {
    redis
        .opsForValue()
        .set("emitkit:workers:" + heartbeat.instanceId(), JSON.writeValueAsString(heartbeat));
  }

  private void declareRetryAndDeadLetterQueues() {
    for (String name : Queues.RETRY_QUEUES) {
      rabbitAdmin.declareQueue(QueueBuilder.durable(name).build());
    }
    rabbitAdmin.declareQueue(QueueBuilder.durable(Queues.DLQ).build());
  }

  private void dropRetryAndDeadLetterQueues() {
    for (String name : Queues.RETRY_QUEUES) {
      rabbitAdmin.deleteQueue(name);
    }
    rabbitAdmin.deleteQueue(Queues.DLQ);
  }

  /**
   * Holds a consumer on the queue so the health call sees one. Boot's CHANNEL cache mode makes
   * {@code Connection.close()} a no-op, so the channel itself is kept and cancelled in {@link
   * #stopConsumer}.
   */
  private void attachConsumer(String queue) throws Exception {
    consumerChannel = connectionFactory.createConnection().createChannel(false);
    consumerTag = consumerChannel.basicConsume(queue, true, (tag, delivery) -> {}, tag -> {});
  }

  private void stopConsumer() throws Exception {
    if (consumerChannel != null) {
      consumerChannel.basicCancel(consumerTag);
      consumerChannel.close();
      consumerChannel = null;
    }
  }

  private static Instant futureReset() {
    return Instant.now().plusSeconds(600);
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
