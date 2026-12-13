package dev.emitkit.api.notifications;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.events.ApprovalRequested;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.Notification;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import io.lettuce.core.api.async.RedisAsyncCommands;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * NTF-06: the feed consumer. Each domain event on {@code emitkit.events} becomes one feed row per
 * recipient in its organization, with the flag, the recipient rule and the redelivery dedupe
 * applied, and each recipient with a new row gets a {@code changed} message after commit.
 *
 * <p>The consumer is single and FIFO, so a marker event sent after an event is processed only once
 * the earlier one is done. {@link #settle()} uses that to prove that nothing was written.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      "emitkit.feed.consumer.auto-startup=true",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({
  RedisTestConfig.class,
  PostgresTestConfig.class,
  RabbitTestConfig.class,
  FlagTestSupport.class
})
@ExtendWith(OutputCaptureExtension.class)
class NTF06ConsumerIT {

  private static final String FEED_QUEUE = "notifications.feed";
  private static final String DLQ = "notifications.feed.dlq";
  private static final String PROJECT_ID = Ids.newUlid();

  @Autowired private RabbitTemplate rabbit;
  @Autowired private AmqpAdmin amqp;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository members;
  @Autowired private NotificationRepository notifications;
  @Autowired private JdbcClient jdbc;
  @Autowired private StringRedisTemplate redis;
  @Autowired private RedisConnectionFactory redisFactory;

  /** ADMIN, EDITOR and VIEWER of {@link #orgA}. */
  private User admin;

  private User editor;
  private User viewer;

  /** ADMIN of {@link #orgB}, a second organization. */
  private User outsider;

  private Organization orgA;
  private Organization orgB;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    purgeQueues();
    admin = users.save(newUser());
    editor = users.save(newUser());
    viewer = users.save(newUser());
    outsider = users.save(newUser());
    orgA = organizations.save(newOrg());
    orgB = organizations.save(newOrg());
    members.save(new OrgMember(orgA.getId(), admin.getId(), Role.ADMIN, RoleSource.MANUAL));
    members.save(new OrgMember(orgA.getId(), editor.getId(), Role.EDITOR, RoleSource.MANUAL));
    members.save(new OrgMember(orgA.getId(), viewer.getId(), Role.VIEWER, RoleSource.MANUAL));
    members.save(new OrgMember(orgB.getId(), outsider.getId(), Role.ADMIN, RoleSource.MANUAL));
    flags.allowOrgs(FeatureFlag.IN_APP_FEED, orgA.getId(), orgB.getId());
  }

  @AfterEach
  void tearDown() {
    flags.resetAll();
    purgeQueues();
    // org_members has no cascade, so it goes first. Notifications cascade from users and orgs.
    jdbc.sql("delete from org_members where org_id = :a or org_id = :b")
        .param("a", orgA.getId())
        .param("b", orgB.getId())
        .update();
    users.deleteAll(List.of(admin, editor, viewer, outsider));
    organizations.deleteAll(List.of(orgA, orgB));
  }

  @Test
  void runFinishedSuccess_createsOneRowPerMemberWithRunView() {
    RunFinished event = runFinished(orgA, "SUCCESS");

    send(event);

    await(() -> rowsFor(event.id()).size() == 3);
    List<Notification> rows = rowsFor(event.id());
    assertThat(rows)
        .extracting(Notification::getUserId)
        .containsExactlyInAnyOrder(admin.getId(), editor.getId(), viewer.getId());
    assertThat(rows)
        .allSatisfy(row -> {
          assertThat(row.getEvent()).isEqualTo(NotificationEvent.RUN_SUCCEEDED);
          assertThat(row.getLink()).isEqualTo("/runs/" + event.runId());
          assertThat(row.getTitle()).isEqualTo("Run succeeded: acme/petstore");
          assertThat(row.getBody()).isEqualTo("v1.4.0");
          assertThat(row.getReadAt()).isNull();
          assertThat(row.getOrgId()).isEqualTo(orgA.getId());
        });
  }

  @Test
  void runFinishedCancelled_createsNoRows() {
    RunFinished event = runFinished(orgA, "CANCELLED");

    send(event);
    settle();

    assertThat(rowsFor(event.id())).isEmpty();
  }

  @Test
  void approvalRequested_adminsOnly() {
    ApprovalRequested event =
        new ApprovalRequested(
            Ids.newUlid(),
            orgA.getId(),
            Instant.now(),
            Ids.newUlid(),
            PROJECT_ID,
            "acme/petstore",
            2);

    send(event);

    await(() -> rowsFor(event.id()).size() == 1);
    Notification row = rowsFor(event.id()).get(0);
    assertThat(row.getUserId()).isEqualTo(admin.getId());
    assertThat(row.getEvent()).isEqualTo(NotificationEvent.APPROVAL_REQUIRED);
    assertThat(row.getLink()).startsWith("/runs/");
    assertThat(row.getTitle()).isEqualTo("Approval required: acme/petstore");
    assertThat(row.getBody()).isEqualTo("2 breaking changes");
  }

  @Test
  void redeliveredEvent_noSecondRow() {
    RunFinished event = runFinished(orgA, "SUCCESS");
    send(event);
    await(() -> rowsFor(event.id()).size() == 3);

    send(event);
    settle();

    assertThat(rowsFor(event.id())).hasSize(3);
  }

  @Test
  void publishFinishedFailed_mapsToPublishFailed_linkToVersions() {
    PublishFinished event =
        new PublishFinished(
            Ids.newUlid(),
            orgA.getId(),
            Instant.now(),
            Ids.newUlid(),
            PROJECT_ID,
            Ids.newUlid(),
            "npm",
            "FAILED",
            null,
            "AUTH");

    send(event);

    await(() -> rowsFor(event.id()).size() == 3);
    assertThat(rowsFor(event.id()))
        .allSatisfy(row -> {
          assertThat(row.getEvent()).isEqualTo(NotificationEvent.PUBLISH_FAILED);
          assertThat(row.getLink()).isEqualTo("/projects/" + PROJECT_ID + "/versions");
          assertThat(row.getTitle()).isEqualTo("Publish failed: npm");
          assertThat(row.getBody()).isEqualTo("npm FAILED");
        });
  }

  @Test
  void otherOrgsMembers_getNoRows() {
    RunFinished event = runFinished(orgA, "SUCCESS");

    send(event);

    await(() -> rowsFor(event.id()).size() == 3);
    assertThat(rowsFor(event.id()))
        .extracting(Notification::getUserId)
        .doesNotContain(outsider.getId());
  }

  @Test
  void flagOffForOrg_writesNothing() {
    flags.allowOrgs(FeatureFlag.IN_APP_FEED, orgB.getId());
    RunFinished event = runFinished(orgA, "SUCCESS");

    send(event);
    settle();

    assertThat(rowsFor(event.id())).isEmpty();
  }

  @Test
  void malformedEnvelope_deadLettered_noRows(CapturedOutput output) {
    String messageId = Ids.newUlid();
    sendRaw("RunFinished", "not json", messageId);

    Message dead = rabbit.receive(DLQ, 10_000);

    assertThat(dead).isNotNull();
    assertThat(new String(dead.getBody(), UTF_8)).isEqualTo("not json");
    assertThat(countRowsForOrg(orgA.getId())).isZero();
    String errorLine =
        output.getAll().lines().filter(l -> l.contains(messageId)).findFirst().orElse("");
    assertThat(errorLine).contains("ERROR");
    // The whole captured output, framework logs included, must never quote the body.
    assertThat(output.getAll()).doesNotContain("not json").doesNotContain("Unrecognized token");
  }

  @Test
  void afterCommit_publishesChangedToEachRecipientChannel() throws Exception {
    List<String> received = new CopyOnWriteArrayList<>();
    RedisMessageListenerContainer container = new RedisMessageListenerContainer();
    container.setConnectionFactory(redisFactory);
    container.afterPropertiesSet();
    container.start();
    try {
      List<ChannelTopic> topics = List.of(channel(admin), channel(editor), channel(viewer));
      container.addMessageListener(
          (message, pattern) ->
              received.add(
                  new String(message.getChannel(), UTF_8)
                      + "|"
                      + new String(message.getBody(), UTF_8)),
          topics);
      for (ChannelTopic topic : topics) {
        await(() -> subscriberCount(topic.getTopic()) >= 1);
      }

      RunFinished event = runFinished(orgA, "SUCCESS");
      send(event);

      await(() -> received.size() == 3);
      assertThat(received)
          .containsExactlyInAnyOrder(
              channel(admin).getTopic() + "|changed",
              channel(editor).getTopic() + "|changed",
              channel(viewer).getTopic() + "|changed");
      // The rows are committed by the time the message arrives.
      assertThat(rowsFor(event.id())).hasSize(3);

      settle();
      assertThat(received).hasSize(3);
    } finally {
      container.stop();
      container.destroy();
    }
  }

  // ---- helpers ----

  private void send(DomainEvent event) {
    MessageProperties props = new MessageProperties();
    props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
    props.setMessageId(event.id());
    props.setType(event.type());
    byte[] body = DomainEventCodec.toJson(event).getBytes(UTF_8);
    rabbit.send(Queues.EVENTS_EXCHANGE, event.type(), new Message(body, props));
  }

  private void sendRaw(String routingKey, String body, String messageId) {
    MessageProperties props = new MessageProperties();
    props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
    props.setMessageId(messageId);
    rabbit.send(Queues.EVENTS_EXCHANGE, routingKey, new Message(body.getBytes(UTF_8), props));
  }

  /**
   * Sends a RunFinished SUCCESS for {@link #orgB}, whose flag is on, and waits for its row. The
   * consumer is FIFO and single, so every earlier message has been handled by then.
   */
  private void settle() {
    RunFinished marker = runFinished(orgB, "SUCCESS");
    send(marker);
    await(() -> rowsFor(marker.id()).size() == 1);
  }

  private RunFinished runFinished(Organization org, String status) {
    return new RunFinished(
        Ids.newUlid(),
        org.getId(),
        Instant.now(),
        Ids.newUlid(),
        PROJECT_ID,
        "acme/petstore",
        null,
        status,
        "MANUAL",
        "1.4.0",
        1_200L,
        null);
  }

  private List<Notification> rowsFor(String sourceEventId) {
    return notifications.findAll().stream()
        .filter(n -> n.getSourceEventId().equals(sourceEventId))
        .toList();
  }

  private long countRowsForOrg(String orgId) {
    return jdbc.sql("select count(*) from notifications where org_id = :org")
        .param("org", orgId)
        .query(Long.class)
        .single();
  }

  private void purgeQueues() {
    amqp.purgeQueue(FEED_QUEUE, false);
    amqp.purgeQueue(DLQ, false);
  }

  private static ChannelTopic channel(User user) {
    return new ChannelTopic("feed:user:" + user.getId());
  }

  /** PUBSUB NUMSUB for one channel. Spring's execute() cannot read a multi-bulk reply. */
  private long subscriberCount(String channel) {
    return redis.execute(
        (RedisCallback<Long>)
            connection -> {
              @SuppressWarnings("unchecked")
              RedisAsyncCommands<byte[], byte[]> lettuce =
                  (RedisAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
              return lettuce
                  .pubsubNumsub(channel.getBytes(UTF_8))
                  .toCompletableFuture()
                  .join()
                  .values()
                  .stream()
                  .findFirst()
                  .orElse(0L);
            });
  }

  private static void await(BooleanSupplier condition) {
    long deadline = System.nanoTime() + SECONDS.toNanos(10);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
    assertThat(condition.getAsBoolean()).as("condition met within 10 s").isTrue();
  }

  private static User newUser() {
    long githubId = ThreadLocalRandom.current().nextLong(1L, 1L << 40);
    return new User(
        null, githubId, "login-" + githubId, "Name", null, "https://avatars.example.com/u/1");
  }

  private static Organization newOrg() {
    String suffix = Ids.newUlid().toLowerCase();
    return new Organization(null, null, "vcs-" + suffix, "org-" + suffix, "Org", false, null);
  }
}
