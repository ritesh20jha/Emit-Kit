package dev.emitkit.api.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.rabbitmq.client.GetResponse;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutboxEvent;
import dev.emitkit.domain.OutboxEventRepository;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * NTF-01: the outbox relay sends rows to {@code emitkit.events} with confirms. The scheduler is off
 * in this context, so each test drives the relay with {@code relay()} and {@code purge()} directly.
 */
@SpringBootTest(
    properties = {
      "emitkit.outbox.relay.enabled=false",
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})
@ExtendWith(OutputCaptureExtension.class)
class OutboxRelayIT {

  private static final String QUEUE = "ntf01.run-finished";
  private static final Instant NOW = Instant.parse("2026-11-29T10:15:30.123Z");

  @Autowired private OutboxEventRepository outbox;
  @Autowired private OrganizationRepository organizations;
  @Autowired private DomainEventPublisher publisher;
  @Autowired private RabbitTemplate rabbit;
  @Autowired private AmqpAdmin amqp;
  @Autowired private TransactionTemplate tx;
  @Autowired private PlatformTransactionManager txManager;
  @Autowired private JdbcClient jdbc;

  private OutboxRelay relay;
  private String orgId;
  private CachingConnectionFactory offline;

  @BeforeEach
  void setUp() {
    relay = new OutboxRelay(outbox, rabbit, tx);
    Queue queue = new Queue(QUEUE, true);
    amqp.declareQueue(queue);
    amqp.declareBinding(
        BindingBuilder.bind(queue)
            .to(new TopicExchange(Queues.EVENTS_EXCHANGE))
            .with("RunFinished"));
    amqp.purgeQueue(QUEUE, false);
    orgId = Ids.newUlid();
    organizations.save(
        new Organization(orgId, null, "vcs-" + orgId, "ntf01-" + orgId, "Outbox IT", false, null));
  }

  @AfterEach
  void tearDown() throws Exception {
    // Outbox rows reference the organization, so they go first.
    jdbc.sql("delete from outbox_events where org_id = :org").param("org", orgId).update();
    organizations.deleteById(orgId);
    amqp.deleteQueue(QUEUE);
    if (offline != null) {
      offline.destroy();
    }
  }

  @Test
  void relay_sendsEnvelopeWithMessageIdAndType_thenSetsPublishedAt() {
    RunFinished event = event(NOW, "acme/petstore-sdk");
    publish(event);

    relay.relay();

    Message message = rabbit.receive(QUEUE, 5_000);
    assertThat(message).isNotNull();
    MessageProperties props = message.getMessageProperties();
    assertThat(props.getMessageId()).isEqualTo(event.id());
    assertThat(props.getType()).isEqualTo("RunFinished");
    assertThat(props.getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
    assertThat(props.getReceivedExchange()).isEqualTo(Queues.EVENTS_EXCHANGE);
    assertThat(props.getReceivedRoutingKey()).isEqualTo("RunFinished");
    assertThat(props.getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
    assertThat(DomainEventCodec.fromJson(new String(message.getBody(), StandardCharsets.UTF_8)))
        .isEqualTo(event);
    assertThat(publishedCount(event.id())).isOne();
  }

  @Test
  void crashBeforePublish_deliveredOnce() {
    // Part 1: the row commits, then the process dies before any tick. A fresh relay recovers it.
    RunFinished first = event(NOW, "acme/one");
    publish(first);
    new OutboxRelay(outbox, rabbit, tx).relay();
    assertThat(drain()).containsExactly(first.id());
    assertThat(publishedCount(first.id())).isOne();

    // Part 2: the broker confirms, then the transaction rolls back, so published_at never commits.
    RunFinished second = event(NOW.plusSeconds(1), "acme/two");
    publish(second);
    new OutboxRelay(outbox, rabbit, rollingBack()).relay();
    assertThat(publishedCount(second.id())).isZero();

    new OutboxRelay(outbox, rabbit, tx).relay();
    List<String> resent = drain();
    assertThat(resent).hasSize(2).containsOnly(second.id());
    assertThat(publishedCount(second.id())).isOne();

    new OutboxRelay(outbox, rabbit, tx).relay();
    assertThat(drain()).isEmpty();
  }

  @Test
  void brokerDown_keepsRow_incrementsAttempts_andPublishedAtStaysNull() throws IOException {
    RunFinished event = event(NOW, "acme/down");
    publish(event);
    OutboxRelay down = brokerDownRelay();

    down.relay();
    assertThat(attempts(event.id())).isOne();
    assertThat(publishedCount(event.id())).isZero();

    down.relay();
    assertThat(attempts(event.id())).isEqualTo(2);
    assertThat(publishedCount(event.id())).isZero();
    assertThat(drain()).isEmpty();
  }

  @Test
  void batchOf250_drainedInThreeTicks_inCreatedAtOrder() {
    List<RunFinished> events =
        IntStream.range(0, 250).mapToObj(i -> event(NOW.plusMillis(i), "acme/batch")).toList();
    tx.executeWithoutResult(s -> events.forEach(publisher::publish));
    List<String> expected = ids(events);

    relay.relay();
    assertThat(drain()).containsExactlyElementsOf(expected.subList(0, 100));
    relay.relay();
    assertThat(drain()).containsExactlyElementsOf(expected.subList(100, 200));
    relay.relay();
    assertThat(drain()).containsExactlyElementsOf(expected.subList(200, 250));
  }

  @Test
  void purge_removesPublishedOlderThan7Days_keepsUnpublished() {
    Instant now = Instant.now();
    String eightDaysOld = insertRow(now.minus(Duration.ofDays(8)));
    String sixDaysOld = insertRow(now.minus(Duration.ofDays(6)));
    String unpublished = insertRow(null);

    relay.purge();

    assertThat(exists(eightDaysOld)).isFalse();
    assertThat(exists(sixDaysOld)).isTrue();
    assertThat(exists(unpublished)).isTrue();
  }

  @Test
  void relayLog_neverContainsPayload(CapturedOutput output) throws IOException {
    String canary = "canary-" + Ids.newUlid();
    RunFinished event = event(NOW, "acme/" + canary);
    publish(event);

    brokerDownRelay().relay();

    assertThat(output.getAll()).doesNotContain(canary);
    String line =
        output
            .getAll()
            .lines()
            .filter(l -> l.contains("outbox relay stopped"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no relay WARN line captured"));
    assertThat(line).contains(event.id()).contains("RunFinished");
  }

  /** A transaction template whose transactions always roll back, after their callback has run. */
  private TransactionTemplate rollingBack() {
    return new TransactionTemplate(txManager) {
      @Override
      public <T> T execute(TransactionCallback<T> action) {
        return super.execute(status -> {
          T result = action.doInTransaction(status);
          status.setRollbackOnly();
          return result;
        });
      }
    };
  }

  /** A relay whose broker port is closed, so every send fails before it reaches the broker. */
  private OutboxRelay brokerDownRelay() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      offline = new CachingConnectionFactory("localhost", socket.getLocalPort());
    }
    offline.getRabbitConnectionFactory().setConnectionTimeout(1_000);
    offline.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.SIMPLE);
    return new OutboxRelay(outbox, new RabbitTemplate(offline), tx);
  }

  private RunFinished event(Instant occurredAt, String repo) {
    return new RunFinished(
        Ids.newUlid(),
        orgId,
        occurredAt,
        Ids.newUlid(),
        Ids.newUlid(),
        repo,
        null,
        "SUCCESS",
        "MANUAL",
        "1.0.0",
        1_200L,
        null);
  }

  private void publish(DomainEvent event) {
    tx.executeWithoutResult(s -> publisher.publish(event));
  }

  private String insertRow(Instant publishedAt) {
    String id = Ids.newUlid();
    OutboxEvent row = new OutboxEvent(id, "RunFinished", orgId, "{}", NOW);
    if (publishedAt != null) {
      row.markPublished(publishedAt);
    }
    outbox.save(row);
    return id;
  }

  /**
   * Returns the message ids of every message on the test queue, without blocking. Each send is
   * confirmed before its tick returns, so the queue is complete when the tick has returned.
   */
  private List<String> drain() {
    List<String> messageIds = new ArrayList<>();
    while (true) {
      GetResponse response = rabbit.execute(channel -> channel.basicGet(QUEUE, true));
      if (response == null) {
        return messageIds;
      }
      messageIds.add(response.getProps().getMessageId());
    }
  }

  private static List<String> ids(List<RunFinished> events) {
    return events.stream().map(DomainEvent::id).toList();
  }

  private long publishedCount(String id) {
    return jdbc.sql(
            "select count(*) from outbox_events where id = :id and published_at is not null")
        .param("id", id)
        .query(Long.class)
        .single();
  }

  private int attempts(String id) {
    return jdbc.sql("select attempts from outbox_events where id = :id")
        .param("id", id)
        .query(Integer.class)
        .single();
  }

  private boolean exists(String id) {
    return jdbc.sql("select count(*) from outbox_events where id = :id")
            .param("id", id)
            .query(Long.class)
            .single()
        == 1;
  }
}
