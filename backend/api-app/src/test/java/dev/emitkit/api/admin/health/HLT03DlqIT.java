package dev.emitkit.api.admin.health;

import static dev.emitkit.common.flags.FeatureFlag.OPS_HEALTH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.audit.AuditRecorder;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * HLT-03: {@code GET /api/v1/admin/dlq} peeks the dead-lettered messages of a queue over AMQP, and
 * {@code POST .../requeue} and {@code POST .../discard} act on one of them, each audited at
 * platform scope. Behind {@link dev.emitkit.api.admin.PlatformAdmin} and the {@code OPS_HEALTH}
 * global flag.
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

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String DLQ = "/api/v1/admin/dlq";
  private static final String HEALTH = "/api/v1/admin/health";
  private static final String PAYLOAD_RUN = "{\"runId\":\"01JXRUN1\",\"kind\":\"generation\"}";
  private static final String REFUSING_FUNCTION = "hlt03_refuse_audit";

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private AmqpAdmin rabbitAdmin;
  @Autowired private ConnectionFactory connectionFactory;
  @Autowired private PlatformTransactionManager transactions;
  @MockitoSpyBean private AuditRecorder recorder;
  @Autowired private RabbitMQContainer rabbitContainer;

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
    declareJobsTopology();
    declarePublishTopology();
    rabbitAdmin.purgeQueue(Queues.DLQ);
    rabbitAdmin.purgeQueue(Queues.PUBLISH_DLQ);
    rabbitAdmin.purgeQueue(Queues.JOBS_QUEUE);
    rabbitAdmin.purgeQueue(Queues.PUBLISH_QUEUE);
  }

  @AfterEach
  void tearDown() {
    rabbitAdmin.deleteQueue(Queues.DLQ);
    rabbitAdmin.deleteQueue(Queues.PUBLISH_DLQ);
    for (String name : Queues.RETRY_QUEUES) {
      rabbitAdmin.deleteQueue(name);
    }
  }

  @Test
  void list_returnsPeekedMessagesWithRunIdAndDeathReason() throws Exception {
    publish(Queues.DLQ, "m-1", PAYLOAD_RUN, deathHeaders("rejected", 3));

    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.queue").value(Queues.DLQ))
        .andExpect(jsonPath("$.messages[0].messageId").value("m-1"))
        .andExpect(jsonPath("$.messages[0].runId").value("01JXRUN1"))
        .andExpect(jsonPath("$.messages[0].jobId").value(nullValue()))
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
        .andExpect(jsonPath("$.messages[0].headers.length()").value(2))
        .andExpect(jsonPath("$.messages[0].headers['x-empty']").doesNotExist())
        .andExpect(jsonPath("$.messages[0].headers['x-death']").doesNotExist());
  }

  @Test
  void list_publishDlq_isServed() throws Exception {
    publish(Queues.PUBLISH_DLQ, "p-1", "{\"jobId\":\"j-1\"}", Map.of());

    mvc.perform(get(DLQ).param("queue", Queues.PUBLISH_DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.queue").value(Queues.PUBLISH_DLQ))
        .andExpect(jsonPath("$.messages[0].messageId").value("p-1"))
        .andExpect(jsonPath("$.messages[0].runId").value(nullValue()))
        .andExpect(jsonPath("$.messages[0].jobId").value("j-1"));
  }

  @Test
  void list_declaredLaterAfterBeingMissing_worksAgain() throws Exception {
    rabbitAdmin.deleteQueue(Queues.PUBLISH_DLQ);
    try {
      mvc.perform(get(DLQ).param("queue", Queues.PUBLISH_DLQ).with(signedInAs(admin)))
          .andExpect(status().is5xxServerError())
          .andExpect(jsonPath("$.code").value("INTERNAL"));
    } finally {
      rabbitAdmin.declareQueue(QueueBuilder.durable(Queues.PUBLISH_DLQ).build());
    }

    mvc.perform(get(DLQ).param("queue", Queues.PUBLISH_DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.messages.length()").value(0));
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

  @Test
  void requeue_publishesToJobsQueueAndAcksDlq() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());

    requeue(Queues.DLQ, id, admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.queue").value(Queues.DLQ))
        .andExpect(jsonPath("$.messageId").value(id))
        .andExpect(jsonPath("$.action").value("REQUEUED"));

    GetResponse job = fetch(Queues.JOBS_QUEUE);
    assertThat(job).isNotNull();
    assertThat(job.getProps().getMessageId()).isEqualTo(id);
    assertThat(text(job)).isEqualTo(PAYLOAD_RUN);
    assertThat(readyCount(Queues.JOBS_QUEUE)).isZero();
    assertThat(readyCount(Queues.DLQ)).isZero();
  }

  @Test
  void requeue_publishDlq_goesToPublishJobs() throws Exception {
    String id = newId();
    publish(Queues.PUBLISH_DLQ, id, "{\"jobId\":\"j-1\"}", Map.of());

    requeue(Queues.PUBLISH_DLQ, id, admin).andExpect(status().isOk());

    GetResponse job = fetch(Queues.PUBLISH_QUEUE);
    assertThat(job).isNotNull();
    assertThat(job.getProps().getMessageId()).isEqualTo(id);
    assertThat(readyCount(Queues.JOBS_QUEUE)).isZero();
    assertThat(readyCount(Queues.PUBLISH_DLQ)).isZero();
  }

  @Test
  void requeue_keepsOtherHeadersAndPropertiesAndDropsXDeath() throws Exception {
    String id = newId();
    Map<String, Object> headers = new LinkedHashMap<>(deathHeaders("rejected", 2));
    headers.put("x-attempt", "3");
    AMQP.BasicProperties properties =
        new AMQP.BasicProperties.Builder()
            .messageId(id)
            .contentType("application/json")
            .type("generation")
            .correlationId("c-1")
            .headers(headers)
            .build();
    publishWith(Queues.DLQ, properties, PAYLOAD_RUN);

    requeue(Queues.DLQ, id, admin).andExpect(status().isOk());

    AMQP.BasicProperties moved = fetch(Queues.JOBS_QUEUE).getProps();
    assertThat(moved.getMessageId()).isEqualTo(id);
    assertThat(moved.getContentType()).isEqualTo("application/json");
    assertThat(moved.getType()).isEqualTo("generation");
    assertThat(moved.getCorrelationId()).isEqualTo("c-1");
    assertThat(moved.getHeaders().get("x-attempt").toString()).isEqualTo("3");
    assertThat(moved.getHeaders()).doesNotContainKey("x-death");
  }

  @Test
  void requeue_publishFails_messageStaysInDlqAndNoAuditRow() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    rabbitAdmin.deleteExchange(Queues.JOBS_EXCHANGE);
    try {
      requeue(Queues.DLQ, id, admin).andExpect(status().is5xxServerError());
    } finally {
      declareJobsTopology();
    }

    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(rowsForTarget(id)).isEmpty();
  }

  @Test
  void requeue_noQueueBound_keepsMessageAndWritesNoAuditRow() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    // Deleting the queue drops its binding; the exchange itself stays declared.
    rabbitAdmin.deleteQueue(Queues.JOBS_QUEUE);
    try {
      requeue(Queues.DLQ, id, admin).andExpect(status().is5xxServerError());
    } finally {
      declareJobsTopology();
    }

    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(rowsForTarget(id)).isEmpty();
  }

  @Test
  void actionOnSecondOfThree_otherTwoStayInOrder() throws Exception {
    String first = newId();
    String second = newId();
    String third = newId();
    publish(Queues.DLQ, first, PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, second, PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, third, PAYLOAD_RUN, Map.of());

    discard(Queues.DLQ, second, admin).andExpect(status().isOk());

    mvc.perform(get(DLQ).param("queue", Queues.DLQ).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.messages.length()").value(2))
        .andExpect(jsonPath("$.messages[0].messageId").value(first))
        .andExpect(jsonPath("$.messages[1].messageId").value(third));
    assertThat(readyCount(Queues.DLQ)).isEqualTo(2);
  }

  @Test
  void concurrentRequeueOfTheSameMessage_publishesOnce() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    CyclicBarrier start = new CyclicBarrier(2);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Callable<Integer> attempt =
          () -> {
            start.await();
            return requeue(Queues.DLQ, id, admin).andReturn().getResponse().getStatus();
          };
      Future<Integer> one = pool.submit(attempt);
      Future<Integer> two = pool.submit(attempt);

      assertThat(List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 404);
    } finally {
      pool.shutdownNow();
    }
    assertThat(readyCount(Queues.JOBS_QUEUE)).isEqualTo(1);
    assertThat(readyCount(Queues.DLQ)).isZero();
  }

  @Test
  void channelClosedMidAction_requeue_failsAndLeavesMessageInDlq() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    dropConnectionAfterAudit("dlq.requeue", id);

    requeue(Queues.DLQ, id, admin).andExpect(status().is5xxServerError());

    assertThat(rowsForTarget(id)).isEmpty();
    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(readyCount(Queues.JOBS_QUEUE)).isZero();
  }

  @Test
  void channelClosedMidAction_discard_failsAndLeavesMessageInDlq() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    dropConnectionAfterAudit("dlq.discard", id);

    discard(Queues.DLQ, id, admin).andExpect(status().is5xxServerError());

    assertThat(rowsForTarget(id)).isEmpty();
    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(readyCount(Queues.JOBS_QUEUE)).isZero();
  }

  @Test
  void actionWaitsForAnotherRequestHoldingTheLock() throws Exception {
    String a = newId();
    String b = newId();
    publish(Queues.DLQ, a, PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, b, PAYLOAD_RUN, Map.of());
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    // The discard of b holds a unacked while it is inside the audit write, so a requeue of a
    // must wait for it, or it would find the queue empty.
    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            doAnswer(
                    invocation -> {
                      entered.countDown();
                      release.await(30, TimeUnit.SECONDS);
                      return invocation.callRealMethod();
                    })
                .when(recorder)
                .record(any(), eq("dlq.discard"), any(), eq(b), any()));
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<Integer> first =
          pool.submit(() -> discard(Queues.DLQ, b, admin).andReturn().getResponse().getStatus());
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      Future<Integer> second =
          pool.submit(() -> requeue(Queues.DLQ, a, admin).andReturn().getResponse().getStatus());

      assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS))
          .isInstanceOf(TimeoutException.class);
      release.countDown();

      assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(200);
      assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(200);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
    assertThat(fetch(Queues.JOBS_QUEUE).getProps().getMessageId()).isEqualTo(a);
    assertThat(readyCount(Queues.DLQ)).isZero();
  }

  @Test
  void discard_acksAndRemovesTheMessage() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());

    discard(Queues.DLQ, id, admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.action").value("DISCARDED"));

    assertThat(readyCount(Queues.DLQ)).isZero();
    assertThat(readyCount(Queues.JOBS_QUEUE)).isZero();
  }

  @Test
  void discard_writesOneDiscardRowWithNoOrgAndNullRunId() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, "not json", Map.of());

    discard(Queues.DLQ, id, admin).andExpect(status().isOk());

    List<Map<String, Object>> rows = rowsForTarget(id);
    assertThat(rows).hasSize(1);
    assertPlatformRow(rows.getFirst(), admin, "dlq.discard", id);
    assertThat(metadata(rows.getFirst()).get("queue").asString()).isEqualTo(Queues.DLQ);
    assertThat(metadata(rows.getFirst()).get("runId").isNull()).isTrue();
    assertThat(metadata(rows.getFirst()).get("jobId").isNull()).isTrue();
  }

  @Test
  void discard_publishDlq_auditRowCarriesTheJobId() throws Exception {
    String id = newId();
    publish(Queues.PUBLISH_DLQ, id, "{\"jobId\":\"j-9\"}", Map.of());

    discard(Queues.PUBLISH_DLQ, id, admin).andExpect(status().isOk());

    List<Map<String, Object>> rows = rowsForTarget(id);
    assertThat(rows).hasSize(1);
    assertThat(metadata(rows.getFirst()).get("jobId").asString()).isEqualTo("j-9");
    assertThat(metadata(rows.getFirst()).get("runId").isNull()).isTrue();
  }

  @Test
  void requeue_writesPlatformScopeAuditRowWithRunId() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());

    requeue(Queues.DLQ, id, admin).andExpect(status().isOk());

    List<Map<String, Object>> rows = rowsForTarget(id);
    assertThat(rows).hasSize(1);
    assertPlatformRow(rows.getFirst(), admin, "dlq.requeue", id);
    assertThat(metadata(rows.getFirst()).get("queue").asString()).isEqualTo(Queues.DLQ);
    assertThat(metadata(rows.getFirst()).get("runId").asString()).isEqualTo("01JXRUN1");
  }

  @Test
  void auditFailure_rollsBackTheAmqpAck() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            doThrow(new IllegalStateException("audit store unavailable"))
                .when(recorder)
                .record(any(), any(), any(), eq(id), any()));

    requeue(Queues.DLQ, id, admin).andExpect(status().is5xxServerError());

    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(readyCount(Queues.JOBS_QUEUE)).isZero();
    assertThat(rowsForTarget(id)).isEmpty();
  }

  @Test
  void auditInsertFailsAtFlush_messageStaysInDlq() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    refuseAuditRowsFor(id, false);
    try {
      discard(Queues.DLQ, id, admin).andExpect(status().is5xxServerError());
    } finally {
      dropAuditRefusal();
    }

    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(rowsForTarget(id)).isEmpty();
  }

  @Test
  void commitFailsAfterTheAck_logsAnErrorWithTheMessageId() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    Logger logger = (Logger) LoggerFactory.getLogger(DlqService.class);
    ListAppender<ILoggingEvent> log = new ListAppender<>();
    log.start();
    logger.addAppender(log);
    refuseAuditRowsFor(id, true);
    try {
      discard(Queues.DLQ, id, admin).andExpect(status().is5xxServerError());
    } finally {
      dropAuditRefusal();
      logger.detachAppender(log);
    }

    // The ack went out before the commit failed, so the message is gone and the row was rolled
    // back.
    assertThat(readyCount(Queues.DLQ)).isZero();
    assertThat(rowsForTarget(id)).isEmpty();
    assertThat(log.list)
        .anySatisfy(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.ERROR);
          assertThat(event.getFormattedMessage())
              .contains(id)
              .contains("dlq.discard")
              .contains("01JXRUN1")
              .contains("may not have been kept");
        });
  }

  @Test
  void unknownMessageId_returns404AndLeavesQueueIntact() throws Exception {
    String id = newId();
    String missing = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());

    discard(Queues.DLQ, missing, admin).andExpect(status().isNotFound());

    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(rowsForTarget(missing)).isEmpty();
  }

  @Test
  void unknownQueueOnAction_returns404() throws Exception {
    discard(Queues.JOBS_QUEUE, "m-1", admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void blankMessageId_returns400() throws Exception {
    for (String action : List.of("requeue", "discard")) {
      mvc.perform(
              post(DLQ + "/" + Queues.DLQ + "/" + action)
                  .contentType(APPLICATION_JSON)
                  .content("{\"messageId\":\" \"}")
                  .with(csrf())
                  .with(signedInAs(admin)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
  }

  @Test
  void actions_nonAdmin_returns404() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());

    requeue(Queues.DLQ, id, caller).andExpect(status().isNotFound());
    discard(Queues.DLQ, id, caller).andExpect(status().isNotFound());

    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(rowsForTarget(id)).isEmpty();
  }

  @Test
  void actions_anonymous_returns401() throws Exception {
    mvc.perform(
            post(DLQ + "/" + Queues.DLQ + "/discard")
                .contentType(APPLICATION_JSON)
                .content("{\"messageId\":\"m-1\"}")
                .with(csrf()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void actions_flagOff_returns404_forAdmin() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    flags.set(OPS_HEALTH, false);

    requeue(Queues.DLQ, id, admin).andExpect(status().isNotFound());
    discard(Queues.DLQ, id, admin).andExpect(status().isNotFound());

    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
    assertThat(rowsForTarget(id)).isEmpty();
  }

  @Test
  void healthCountsEveryDeadLetter_whileAnActionHoldsMessagesForLessThanTheWait() throws Exception {
    declareRetryQueues();
    String first = newId();
    String second = newId();
    String third = newId();
    publish(Queues.DLQ, first, PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, second, PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, third, PAYLOAD_RUN, Map.of());
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    holdAuditWrite("dlq.discard", second, entered, release);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<Integer> discarding =
          pool.submit(
              () -> discard(Queues.DLQ, second, admin).andReturn().getResponse().getStatus());
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      Future<ResultActions> health =
          pool.submit(() -> mvc.perform(get(HEALTH).with(signedInAs(admin))));
      Thread.sleep(200);
      release.countDown();

      // The discard holds first unacked until it finishes, so only a read after it counts both.
      health
          .get(30, TimeUnit.SECONDS)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.rabbitmq.available").value(true))
          .andExpect(jsonPath("$.rabbitmq.queues[4].name").value(Queues.DLQ))
          .andExpect(jsonPath("$.rabbitmq.queues[4].messages").value(2));
      assertThat(discarding.get(30, TimeUnit.SECONDS)).isEqualTo(200);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void healthStillAnswersInTime_whileAnActionHoldsMessagesLongerThanTheWait() throws Exception {
    declareRetryQueues();
    String held = newId();
    String other = newId();
    publish(Queues.DLQ, held, PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, other, PAYLOAD_RUN, Map.of());
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    holdAuditWrite("dlq.discard", held, entered, release);
    ExecutorService pool = Executors.newFixedThreadPool(1);
    try {
      Future<Integer> discarding =
          pool.submit(() -> discard(Queues.DLQ, held, admin).andReturn().getResponse().getStatus());
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

      long started = System.nanoTime();
      mvc.perform(get(HEALTH).with(signedInAs(admin)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.rabbitmq.available").value(true));
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));

      release.countDown();
      assertThat(discarding.get(30, TimeUnit.SECONDS)).isEqualTo(200);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void actionGivesConflict_whenAnotherRequestHoldsTheLockLongerThanTheWait() throws Exception {
    String held = newId();
    String waiting = newId();
    publish(Queues.DLQ, held, PAYLOAD_RUN, Map.of());
    publish(Queues.DLQ, waiting, PAYLOAD_RUN, Map.of());
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    holdAuditWrite("dlq.discard", held, entered, release);
    ExecutorService pool = Executors.newFixedThreadPool(1);
    try {
      Future<Integer> discarding =
          pool.submit(() -> discard(Queues.DLQ, held, admin).andReturn().getResponse().getStatus());
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

      discard(Queues.DLQ, waiting, admin)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("CONFLICT"));

      release.countDown();
      assertThat(discarding.get(30, TimeUnit.SECONDS)).isEqualTo(200);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
    assertThat(rowsForTarget(waiting)).isEmpty();
    assertThat(readyCount(Queues.DLQ)).isEqualTo(1);
  }

  @Test
  void requeueUnderMemoryAlarm_failsInTime_andKeepsTheMessage() throws Exception {
    String id = newId();
    publish(Queues.DLQ, id, PAYLOAD_RUN, Map.of());
    rabbitctl("set_vm_memory_high_watermark", "absolute", "1");
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<ResultActions> answer = pool.submit(() -> requeue(Queues.DLQ, id, admin));
      answer.get(20, TimeUnit.SECONDS).andExpect(status().is5xxServerError());
    } finally {
      rabbitctl("set_vm_memory_high_watermark", "0.4");
      awaitTrue(
          () ->
              rabbitContainer
                      .execInContainer("rabbitmq-diagnostics", "-q", "check_local_alarms")
                      .getExitCode()
                  == 0,
          Duration.ofSeconds(60));
      pool.shutdownNow();
    }

    // The close that gives the message back runs after the held publish, so once the message is
    // ready again the publish has already reached the jobs queue; that duplicate is accepted.
    awaitTrue(() -> readyCount(Queues.DLQ) == 1, Duration.ofSeconds(60));
    assertThat(rowsForTarget(id)).isEmpty();
    rabbitAdmin.purgeQueue(Queues.JOBS_QUEUE);
  }

  /**
   * Writes the audit row for the action on {@code id}, then drops the connection, which closes the
   * channel the action is still using.
   */
  private void dropConnectionAfterAudit(String action, String id) {
    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            doAnswer(
                    invocation -> {
                      invocation.callRealMethod();
                      ((CachingConnectionFactory) connectionFactory).resetConnection();
                      return null;
                    })
                .when(recorder)
                .record(any(), eq(action), any(), eq(id), any()));
  }

  private void declareRetryQueues() {
    for (String name : Queues.RETRY_QUEUES) {
      rabbitAdmin.declareQueue(QueueBuilder.durable(name).build());
    }
  }

  /**
   * Makes the audit write of {@code action} on {@code id} signal {@code entered}, then wait for
   * {@code release}.
   */
  private void holdAuditWrite(
      String action, String id, CountDownLatch entered, CountDownLatch release) {
    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            doAnswer(
                    invocation -> {
                      entered.countDown();
                      release.await(30, TimeUnit.SECONDS);
                      return invocation.callRealMethod();
                    })
                .when(recorder)
                .record(any(), eq(action), any(), eq(id), any()));
  }

  /** Runs rabbitmqctl in the broker container and fails the test when it does not succeed. */
  private void rabbitctl(String... args) throws Exception {
    String[] command = new String[args.length + 1];
    command[0] = "rabbitmqctl";
    System.arraycopy(args, 0, command, 1, args.length);
    assertThat(rabbitContainer.execInContainer(command).getExitCode()).isZero();
  }

  /** Polls {@code condition} until it holds, failing after {@code within}. */
  private static void awaitTrue(Callable<Boolean> condition, Duration within) throws Exception {
    long deadline = System.nanoTime() + within.toNanos();
    while (!condition.call()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("condition not met within " + within);
      }
      Thread.sleep(200);
    }
  }

  private void declareDeadLetterQueues() {
    rabbitAdmin.declareQueue(QueueBuilder.durable(Queues.DLQ).build());
    rabbitAdmin.declareQueue(QueueBuilder.durable(Queues.PUBLISH_DLQ).build());
  }

  /** The jobs exchange, its queue and their binding, as the api declares them at startup. */
  private void declareJobsTopology() {
    DirectExchange exchange = new DirectExchange(Queues.JOBS_EXCHANGE);
    Queue queue = QueueBuilder.durable(Queues.JOBS_QUEUE).build();
    rabbitAdmin.declareExchange(exchange);
    rabbitAdmin.declareQueue(queue);
    rabbitAdmin.declareBinding(
        BindingBuilder.bind(queue).to(exchange).with(Queues.JOBS_ROUTING_KEY));
  }

  /** The publish exchange and queue, which the publish workers declare in production. */
  private void declarePublishTopology() {
    DirectExchange exchange = new DirectExchange(Queues.PUBLISH_EXCHANGE);
    Queue queue = QueueBuilder.durable(Queues.PUBLISH_QUEUE).build();
    rabbitAdmin.declareExchange(exchange);
    rabbitAdmin.declareQueue(queue);
    rabbitAdmin.declareBinding(
        BindingBuilder.bind(queue).to(exchange).with(Queues.PUBLISH_ROUTING_KEY));
  }

  /** Publishes to the default exchange, which routes by queue name, and waits for the confirm. */
  private void publish(String queue, String messageId, String body, Map<String, Object> headers)
      throws Exception {
    publishWith(
        queue,
        new AMQP.BasicProperties.Builder().messageId(messageId).headers(headers).build(),
        body);
  }

  private void publishWith(String queue, AMQP.BasicProperties properties, String body)
      throws Exception {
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

  /** Takes one message off a queue with an auto-ack, or returns null when the queue is empty. */
  private GetResponse fetch(String queue) throws Exception {
    Channel channel = connectionFactory.createConnection().createChannel(false);
    try {
      return channel.basicGet(queue, true);
    } finally {
      channel.close();
    }
  }

  private ResultActions requeue(String queue, String messageId, User user) throws Exception {
    return act("requeue", queue, messageId, user);
  }

  private ResultActions discard(String queue, String messageId, User user) throws Exception {
    return act("discard", queue, messageId, user);
  }

  private ResultActions act(String action, String queue, String messageId, User user)
      throws Exception {
    return mvc.perform(
        post(DLQ + "/" + queue + "/" + action)
            .contentType(APPLICATION_JSON)
            .content("{\"messageId\":\"" + messageId + "\"}")
            .with(csrf())
            .with(signedInAs(user)));
  }

  /**
   * Makes the audit insert for {@code id} fail, at the flush or, when {@code atCommit}, at commit.
   */
  private void refuseAuditRowsFor(String id, boolean atCommit) {
    jdbc.sql(
            "CREATE OR REPLACE FUNCTION "
                + REFUSING_FUNCTION
                + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
                + " IF NEW.target_id = '"
                + id
                + "' THEN RAISE EXCEPTION 'audit row refused'; END IF; RETURN NEW; END $$")
        .update();
    jdbc.sql(
            atCommit
                ? "CREATE CONSTRAINT TRIGGER "
                    + REFUSING_FUNCTION
                    + " AFTER INSERT ON audit_events DEFERRABLE INITIALLY DEFERRED"
                    + " FOR EACH ROW EXECUTE FUNCTION "
                    + REFUSING_FUNCTION
                    + "()"
                : "CREATE TRIGGER "
                    + REFUSING_FUNCTION
                    + " BEFORE INSERT ON audit_events FOR EACH ROW EXECUTE FUNCTION "
                    + REFUSING_FUNCTION
                    + "()")
        .update();
  }

  private void dropAuditRefusal() {
    jdbc.sql("DROP TRIGGER IF EXISTS " + REFUSING_FUNCTION + " ON audit_events").update();
    jdbc.sql("DROP FUNCTION IF EXISTS " + REFUSING_FUNCTION + "()").update();
  }

  /** The audit rows of one message. Rows are append-only, so each test uses its own id. */
  private List<Map<String, Object>> rowsForTarget(String targetId) {
    return jdbc.sql(
            "select org_id, actor_type, actor_id, action, target_type, target_id,"
                + " metadata::text as metadata from audit_events where target_id = :id"
                + " order by created_at, id")
        .param("id", targetId)
        .query()
        .listOfRows();
  }

  private static void assertPlatformRow(
      Map<String, Object> row, User operator, String action, String targetId) {
    assertThat(row)
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", operator.getId())
        .containsEntry("action", action)
        .containsEntry("target_type", "DLQ_MESSAGE")
        .containsEntry("target_id", targetId);
    assertThat(row.get("org_id")).isNull();
  }

  private static JsonNode metadata(Map<String, Object> row) {
    return JSON.readTree((String) row.get("metadata"));
  }

  /** A message id no other test uses, so its audit rows are found by it alone. */
  private static String newId() {
    return "m-" + Ids.newUlid().toLowerCase(Locale.ROOT);
  }

  private static String text(GetResponse response) {
    return new String(response.getBody(), StandardCharsets.UTF_8);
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
