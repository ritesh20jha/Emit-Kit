package dev.emitkit.api.admin.health;

import static dev.emitkit.common.flags.FeatureFlag.OPS_HEALTH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * HLT-03: {@code GET /api/v1/admin/dlq} peeks the dead-lettered messages of a queue over AMQP.
 * Behind {@link dev.emitkit.api.admin.PlatformAdmin} and the {@code OPS_HEALTH} global flag.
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
class HLT03DlqIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String DLQ = "/api/v1/admin/dlq";
  private static final String PAYLOAD_RUN = "{\"runId\":\"01JXRUN1\",\"kind\":\"generation\"}";

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private AmqpAdmin rabbitAdmin;
  @Autowired private ConnectionFactory connectionFactory;

  private User caller;
  private User admin;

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

    declareDeadLetterQueues();
    rabbitAdmin.purgeQueue(Queues.DLQ);
    rabbitAdmin.purgeQueue(Queues.PUBLISH_DLQ);
  }

  @AfterEach
  void tearDown() {
    rabbitAdmin.deleteQueue(Queues.DLQ);
    rabbitAdmin.deleteQueue(Queues.PUBLISH_DLQ);
  }

  @Test
  void list_returnsPeekedMessagesWithRunIdAndDeathReason() throws Exception {
    publish(Queues.DLQ, "m-1", PAYLOAD_RUN, deathHeaders("rejected", 3));

    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.queue").value(Queues.DLQ))
        .andExpect(jsonPath("$.messages[0].messageId").value("m-1"))
        .andExpect(jsonPath("$.messages[0].runId").value("01JXRUN1"))
        .andExpect(jsonPath("$.messages[0].deathReason").value("rejected"))
        .andExpect(jsonPath("$.messages[0].deathCount").value(3))
        .andExpect(jsonPath("$.messages[0].exchange").value(""))
        .andExpect(jsonPath("$.messages[0].routingKey").value(Queues.DLQ))
        .andExpect(jsonPath("$.truncated").value(false));
  }

  @Test
  void list_returnsAtMost50AndSetsTruncated() throws Exception {
    for (int i = 0; i < 60; i++) {
      publish(Queues.DLQ, "m-" + i, PAYLOAD_RUN, Map.of());
    }

    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.messages.length()").value(50))
        .andExpect(jsonPath("$.messages[0].messageId").value("m-0"))
        .andExpect(jsonPath("$.messages[49].messageId").value("m-49"))
        .andExpect(jsonPath("$.truncated").value(true));
  }

  @Test
  void list_leavesTheQueueUnchanged() throws Exception {
    publish(Queues.DLQ, "m-0", PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, "m-1", PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, "m-2", PAYLOAD_RUN, Map.of());

    for (int peek = 0; peek < 2; peek++) {
      mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.messages.length()").value(3))
          .andExpect(jsonPath("$.messages[0].messageId").value("m-0"))
          .andExpect(jsonPath("$.messages[1].messageId").value("m-1"))
          .andExpect(jsonPath("$.messages[2].messageId").value("m-2"));
    }
  }

  @Test
  void list_releasesEveryPeekedMessageToTheQueue() throws Exception {
    for (int i = 0; i < 5; i++) {
      publish(Queues.DLQ, "m-" + i, PAYLOAD_RUN, Map.of());
    }

    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.messages.length()").value(5));

    // A passive declare counts only ready messages, so unacked peeks would show as zero here.
    assertThat(readyCount(Queues.DLQ)).isEqualTo(5);
    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.messages.length()").value(5))
        .andExpect(jsonPath("$.messages[0].messageId").value("m-0"))
        .andExpect(jsonPath("$.messages[4].messageId").value("m-4"));
  }

  @Test
  void list_unknownQueue_returns404() throws Exception {
    mvc.perform(get(DLQ).param("queue", Queues.JOBS_QUEUE).with(signedInAs(admin)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void list_missingQueueParam_returns400() throws Exception {
    mvc.perform(get(DLQ).with(signedInAs(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void list_nonJsonPayload_runIdIsNull() throws Exception {
    publish(Queues.DLQ, "m-1", "not json", Map.of());
    publish(Queues.DLQ, "m-2", "[1,2]", Map.of());

    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.messages[0].messageId").value("m-1"))
        .andExpect(jsonPath("$.messages[0].runId").value(nullValue()))
        .andExpect(jsonPath("$.messages[1].runId").value(nullValue()));
  }

  @Test
  void list_deathCountSumsEntries_andReasonComesFromTheFirst() throws Exception {
    Map<String, Object> twoDeaths =
        Map.of("x-death", List.of(deathEntry("rejected", 2L), deathEntry("expired", 1L)));
    publish(Queues.DLQ, "m-1", PAYLOAD_RUN, twoDeaths);
    publish(Queues.DLQ, "m-2", PAYLOAD_RUN, Map.of());

    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.messages[0].deathReason").value("rejected"))
        .andExpect(jsonPath("$.messages[0].deathCount").value(3))
        .andExpect(jsonPath("$.messages[1].deathReason").value(nullValue()))
        .andExpect(jsonPath("$.messages[1].deathCount").value(0));
  }

  @Test
  void list_headersAreStrings_exceptXDeath_andMessageIdFallsBackToPayloadHash() throws Exception {
    Map<String, Object> headers = new LinkedHashMap<>(deathHeaders("rejected", 1));
    headers.put("x-attempt", 3);
    headers.put("x-note", "retry later");
    headers.put("x-empty", null);
    publish(Queues.DLQ, null, "hello", headers);

    // sha256("hello") starts 2cf24dba5fb0a30e26e83b2ac5b9e29e.
    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.messages[0].messageId").value("2cf24dba5fb0a30e26e83b2ac5b9e29e"))
        .andExpect(jsonPath("$.messages[0].headers['x-attempt']").value("3"))
        .andExpect(jsonPath("$.messages[0].headers['x-note']").value("retry later"))
        .andExpect(jsonPath("$.messages[0].headers['x-empty']").value(nullValue()))
        .andExpect(jsonPath("$.messages[0].headers['x-death']").doesNotExist());
  }

  @Test
  void list_publishDlq_isServed() throws Exception {
    publish(Queues.PUBLISH_DLQ, "p-1", "{\"jobId\":\"j-1\"}", Map.of());

    mvc.perform(get(DLQ).param("queue", Queues.PUBLISH_DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.queue").value(Queues.PUBLISH_DLQ))
        .andExpect(jsonPath("$.messages[0].messageId").value("p-1"))
        .andExpect(jsonPath("$.messages[0].runId").value(nullValue()));
  }

  @Test
  void list_nonAdmin_returns404() throws Exception {
    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(caller)))
        .andExpect(status().isNotFound());
  }

  @Test
  void list_anonymous_returns401() throws Exception {
    mvc.perform(get(DLQ).param("queue", Queues.DLQ))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void list_flagOff_returns404_forAdmin() throws Exception {
    flags.set(OPS_HEALTH, false);

    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isNotFound());
  }

  private void declareDeadLetterQueues() {
    rabbitAdmin.declareQueue(QueueBuilder.durable(Queues.DLQ).build());
    rabbitAdmin.declareQueue(QueueBuilder.durable(Queues.PUBLISH_DLQ).build());
  }

  /** Publishes to the default exchange, which routes by queue name, and waits for the confirm. */
  private void publish(String queue, String messageId, String body, Map<String, Object> headers)
      throws Exception {
    AMQP.BasicProperties properties =
        new AMQP.BasicProperties.Builder().messageId(messageId).headers(headers).build();
    Channel channel = connectionFactory.createConnection().createChannel(false);
    try {
      channel.confirmSelect();
      channel.basicPublish("", queue, properties, body.getBytes(StandardCharsets.UTF_8));
      channel.waitForConfirmsOrDie(10_000);
    } finally {
      channel.close();
    }
  }

  private long readyCount(String queue) throws Exception {
    Channel channel = connectionFactory.createConnection().createChannel(false);
    try {
      return channel.queueDeclarePassive(queue).getMessageCount();
    } finally {
      channel.close();
    }
  }

  private static Map<String, Object> deathHeaders(String reason, long count) {
    Map<String, Object> headers = new LinkedHashMap<>();
    headers.put("x-death", List.of(deathEntry(reason, count)));
    return headers;
  }

  /** One x-death entry as RabbitMQ writes it: the count is a long, the routing keys a list. */
  private static Map<String, Object> deathEntry(String reason, long count) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("reason", reason);
    entry.put("count", count);
    entry.put("exchange", Queues.JOBS_EXCHANGE);
    entry.put("routing-keys", List.of(Queues.JOBS_ROUTING_KEY));
    return entry;
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
