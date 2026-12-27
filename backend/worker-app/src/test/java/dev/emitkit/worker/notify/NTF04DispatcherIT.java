package dev.emitkit.worker.notify;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.messaging.NotificationDeliveryJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.NotificationChannel;
import dev.emitkit.domain.NotificationChannelKind;
import dev.emitkit.domain.NotificationChannelRepository;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationRule;
import dev.emitkit.domain.NotificationRuleRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.worker.notify.NotificationTestSupport.FakeInviteHandler;
import dev.emitkit.worker.notify.NotificationTestSupport.FlagSwitch;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * NTF-04 against real PostgreSQL, RabbitMQ and Redis, with the worker's listeners running as in
 * production. The dispatcher consumes {@code notifications.dispatch}; the deliverer will be added
 * later. Tests that send a negative case call the dispatcher bean directly: the call is
 * synchronous, so a sentinel dispatched right after it proves the earlier event was handled.
 * Positive cases and the malformed-envelope case go through the broker. {@link #isolate()} stops
 * the dispatcher, purges the notification queues and starts it again before every test.
 */
// runc: the sandbox startup check must not need a sandbox daemon.
@SpringBootTest(
    properties = {
      "emitkit.worker.retry-ttls=200ms,200ms,200ms",
      "emitkit.vault.cipher=local",
      "emitkit.sandbox.runtime=runc",
      "spring.flyway.enabled=true"
    })
@ActiveProfiles("test")
@Testcontainers
@Import(NotificationTestSupport.Config.class)
// The flag switch and the fake handler are shared singletons; a fresh context keeps other classes
// from seeing their state.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NTF04DispatcherIT {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.6-alpine");

  @Container @ServiceConnection
  static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

  @Container
  @ServiceConnection(name = "redis")
  static GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.10.3-alpine")).withExposedPorts(6379);

  private static final Duration RECEIVE = Duration.ofSeconds(5);
  private static final String SENTINEL_ORG = "sentinel-org";
  private static final String SENTINEL_CHANNEL = "sentinel-channel";
  private static final AtomicLong SEQUENCE = new AtomicLong();
  private static final List<String> NOTIFICATION_QUEUES =
      List.of(
          Queues.NOTIFICATIONS_DISPATCH_QUEUE,
          Queues.NOTIFICATIONS_DELIVER_QUEUE,
          Queues.NOTIFICATIONS_RETRY_QUEUES.get(0),
          Queues.NOTIFICATIONS_RETRY_QUEUES.get(1),
          Queues.NOTIFICATIONS_RETRY_QUEUES.get(2));

  @MockitoSpyBean private RabbitTemplate rabbitTemplate;
  @Autowired private RabbitListenerEndpointRegistry registry;
  @Autowired private NotificationDispatcher dispatcher;
  @Autowired private RuleMatcher ruleMatcher;
  @Autowired private FlagSwitch flags;
  @Autowired private FakeInviteHandler inviteHandler;
  @Autowired private JdbcClient jdbc;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private NotificationChannelRepository channels;
  @Autowired private NotificationRuleRepository rules;

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private String userId;

  @BeforeEach
  void isolate() {
    // The deliverer runs in this context too; it would take the jobs these tests read.
    NotificationTestSupport.stopListenerIfPresent(registry, NotificationDeliverer.LISTENER_ID);
    NotificationTestSupport.stopListenerIfPresent(registry, NotificationDispatcher.LISTENER_ID);
    NotificationTestSupport.purgeQueues(rabbitTemplate, NOTIFICATION_QUEUES);
    NotificationTestSupport.startListenerIfPresent(registry, NotificationDispatcher.LISTENER_ID);
    jdbc.sql("DELETE FROM notification_rules").update();
    jdbc.sql("DELETE FROM notification_channels").update();
    flags.resetAll();
    inviteHandler.reset();

    long n = SEQUENCE.incrementAndGet();
    userId =
        users
            .saveAndFlush(
                new User(
                    null, n, "user" + n, "User " + n, "user" + n + "@example.com", "https://a"))
            .getId();

    log.start();
    dispatcherLogger().addAppender(log);
  }

  @AfterEach
  void detachLog() {
    dispatcherLogger().detachAppender(log);
    log.stop();
  }

  // ---- topology (Task 1) -------------------------------------------------------------------

  @Test
  void topology_declaresDispatchBoundToEventsWithHash() {
    // The dispatcher must not consume the probe, so it is stopped while the test reads the queue.
    NotificationTestSupport.stopListenerIfPresent(registry, NotificationDispatcher.LISTENER_ID);
    try {
      // An arbitrary routing key must still reach the dispatch queue: the binding is "#".
      byte[] body = "{\"type\":\"Anything\"}".getBytes(UTF_8);
      rabbitTemplate.send(
          Queues.EVENTS_EXCHANGE, "some.unrelated.key", new Message(body, new MessageProperties()));

      Message received = rabbitTemplate.receive(Queues.NOTIFICATIONS_DISPATCH_QUEUE, 5000);

      assertThat(received).isNotNull();
      assertThat(received.getBody()).isEqualTo(body);
    } finally {
      NotificationTestSupport.startListenerIfPresent(registry, NotificationDispatcher.LISTENER_ID);
    }
  }

  @Test
  void topology_retryQueuesHaveTtlAndDefaultDeadLetter() {
    Map<String, Integer> expectedTtls =
        Map.of(
            "notifications.retry.2s", 2_000,
            "notifications.retry.10s", 10_000,
            "notifications.retry.60s", 60_000);
    // Order matters: index 0 is the 2 s queue, the first retry.
    assertThat(Queues.NOTIFICATIONS_RETRY_QUEUES)
        .containsExactly(
            "notifications.retry.2s", "notifications.retry.10s", "notifications.retry.60s");

    for (Map.Entry<String, Integer> entry : expectedTtls.entrySet()) {
      // Passive first, so a missing queue fails rather than being created here. The typed
      // redeclare of an existing queue fails with PRECONDITION_FAILED when any argument differs,
      // so this throws if the TTL, dead-letter exchange or routing key is wrong.
      Map<String, Object> args =
          Map.of(
              "x-message-ttl",
              entry.getValue(),
              "x-dead-letter-exchange",
              "",
              "x-dead-letter-routing-key",
              Queues.NOTIFICATIONS_DELIVER_QUEUE);
      rabbitTemplate.execute(channel -> {
        channel.queueDeclarePassive(entry.getKey());
        channel.queueDeclare(entry.getKey(), true, false, false, args);
        return null;
      });
    }
  }

  @Test
  void deliveryJob_roundTripsThroughWorkerConverter() {
    NotificationDeliveryJob channelJob =
        new NotificationDeliveryJob("{\"type\":\"RunFinished\"}", "channel-1", 2);
    NotificationDeliveryJob directJob =
        new NotificationDeliveryJob("{\"type\":\"InviteCreated\"}", null, 0);

    rabbitTemplate.convertAndSend(Queues.NOTIFICATIONS_DELIVER_QUEUE, channelJob);
    rabbitTemplate.convertAndSend(Queues.NOTIFICATIONS_DELIVER_QUEUE, directJob);

    assertThat(rabbitTemplate.receiveAndConvert(Queues.NOTIFICATIONS_DELIVER_QUEUE, 5000))
        .isEqualTo(channelJob);
    assertThat(rabbitTemplate.receiveAndConvert(Queues.NOTIFICATIONS_DELIVER_QUEUE, 5000))
        .isEqualTo(directJob);
  }

  @Test
  void queueNamesArePinned() {
    assertThat(Queues.NOTIFICATIONS_DISPATCH_QUEUE).isEqualTo("notifications.dispatch");
    assertThat(Queues.NOTIFICATIONS_DELIVER_QUEUE).isEqualTo("notifications.deliver");
  }

  @Test
  void dispatcherListener_acksAutoWithConcurrencyTwo() {
    // application.yml sets manual acks and concurrency 4; the annotation must override both.
    SimpleMessageListenerContainer container =
        (SimpleMessageListenerContainer)
            registry.getListenerContainer(NotificationDispatcher.LISTENER_ID);

    assertThat(container.getQueueNames()).containsExactly(Queues.NOTIFICATIONS_DISPATCH_QUEUE);
    assertThat(container.getAcknowledgeMode()).isEqualTo(AcknowledgeMode.AUTO);
    // Concurrency is not readable from the container, so count the consumers it actually runs.
    await()
        .atMost(RECEIVE)
        .untilAsserted(() -> assertThat(container.getActiveConsumerCount()).isEqualTo(2));
  }

  // ---- positive cases, through the broker -------------------------------------------------

  @Test
  void emailRule_projectMatch_publishesOneDeliveryPerChannel() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String first = newChannel(orgId, true);
    String second = newChannel(orgId, true);
    rule(orgId, projectId, NotificationEvent.RUN_FAILED, first);
    rule(orgId, projectId, NotificationEvent.RUN_FAILED, second);
    flags.allowOrgs(orgId);
    RunFinished event = runFinished(orgId, projectId, "FAILED");

    publishToBus(event);

    List<NotificationDeliveryJob> jobs = awaitJobs(2);
    assertThat(jobs)
        .extracting(NotificationDeliveryJob::channelId)
        .containsExactlyInAnyOrder(first, second);
    assertThat(jobs)
        .allSatisfy(job -> {
          assertThat(job.eventJson()).isEqualTo(DomainEventCodec.toJson(event));
          assertThat(job.failedAttempts()).isZero();
        });
    assertNoMoreJobs();
  }

  @Test
  void allProjectsRule_matchesAnyProject() {
    String orgId = newOrg();
    String projectA = newProject(orgId);
    String projectB = newProject(orgId);
    String channel = newChannel(orgId, true);
    rule(orgId, null, NotificationEvent.RUN_SUCCEEDED, channel);
    flags.allowOrgs(orgId);

    publishToBus(runFinished(orgId, projectA, "SUCCESS"));
    publishToBus(runFinished(orgId, projectB, "SUCCESS"));

    assertThat(awaitJobs(2)).extracting(NotificationDeliveryJob::channelId).containsOnly(channel);
    assertNoMoreJobs();
  }

  @Test
  void projectAndAllProjectsRulesOnSameChannel_publishOneJob() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel = newChannel(orgId, true);
    rule(orgId, projectId, NotificationEvent.RUN_FAILED, channel);
    rule(orgId, null, NotificationEvent.RUN_FAILED, channel);
    flags.allowOrgs(orgId);

    publishToBus(runFinished(orgId, projectId, "FAILED"));

    assertThat(awaitJobs(1))
        .extracting(NotificationDeliveryJob::channelId)
        .containsExactly(channel);
    assertNoMoreJobs();
  }

  @Test
  void directEvent_publishesOneDirectJob_evenWhenNotificationsOff() {
    String orgId = newOrg();
    inviteHandler.enable(true);
    flags.allowOrgs(SENTINEL_ORG);
    InviteCreated event = inviteCreated(orgId);

    publishToBus(event);

    List<NotificationDeliveryJob> jobs = awaitJobs(1);
    assertThat(jobs.get(0).channelId()).isNull();
    assertThat(jobs.get(0).failedAttempts()).isZero();
    assertThat(jobs.get(0).eventJson()).isEqualTo(DomainEventCodec.toJson(event));
    assertNoMoreJobs();
  }

  @Test
  void testNotification_deliversOnlyToNamedChannel_ignoringRules() {
    String orgId = newOrg();
    String named = newChannel(orgId, true);
    String other = newChannel(orgId, true);
    rule(orgId, null, NotificationEvent.RUN_FAILED, other);
    flags.allowOrgs(orgId);

    publishToBus(testNotification(orgId, named));

    assertThat(awaitJobs(1)).extracting(NotificationDeliveryJob::channelId).containsExactly(named);
    assertNoMoreJobs();
  }

  @Test
  void malformedEnvelope_ackedAndLoggedAtError() throws Exception {
    // The body holds a value that must never reach a log line. The root logger is watched, not
    // only the dispatcher's, so a framework log that quotes the body is caught too.
    ListAppender<ILoggingEvent> rootLog = new ListAppender<>();
    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    rootLog.start();
    root.addAppender(rootLog);
    try {
      Message malformed =
          MessageBuilder.withBody("{\"secret\":\"hunter2\"".getBytes(UTF_8))
              .setContentType(MessageProperties.CONTENT_TYPE_JSON)
              .setMessageId("msg-malformed")
              .build();

      rabbitTemplate.send(Queues.EVENTS_EXCHANGE, "RunFinished", malformed);

      await().atMost(RECEIVE).until(() -> errorLogs().size() >= 1);
      // Acked, not requeued: the error count stays at one, and the queue is empty.
      await()
          .during(Duration.ofSeconds(1))
          .atMost(Duration.ofSeconds(5))
          .until(() -> errorLogs().size() == 1);
      assertThat(errorLogs().get(0).getFormattedMessage()).contains("msg-malformed");
      // Copied first: the root appender may still receive lines from other threads.
      assertThat(List.copyOf(rootLog.list))
          .allSatisfy(entry -> assertThat(renderedText(entry)).doesNotContain("hunter2"));
      assertThat(queueDepth(Queues.NOTIFICATIONS_DISPATCH_QUEUE)).isZero();
    } finally {
      root.detachAppender(rootLog);
      rootLog.stop();
    }
  }

  @Test
  void decodeFailure_anyRuntimeException_loggedAndAcked() {
    // A body that cannot be read throws IllegalStateException, which is not an
    // IllegalArgumentException. It must not escape the AUTO listener, or the message would be
    // requeued forever.
    MessageProperties properties = new MessageProperties();
    properties.setMessageId("msg-unreadable-body");
    Message message =
        new Message(new byte[0], properties) {
          @Override
          public byte[] getBody() {
            throw new IllegalStateException("body unreadable");
          }
        };

    dispatcher.onEvent(message);

    assertThat(errorLogs())
        .anySatisfy(entry ->
            assertThat(entry.getFormattedMessage())
                .contains("msg-unreadable-body", IllegalStateException.class.getName()));
  }

  // ---- negative cases, dispatched directly -----------------------------------------------

  @Test
  void ruleWithOtherProject_noDelivery() {
    String orgId = newOrg();
    String projectP = newProject(orgId);
    String projectQ = newProject(orgId);
    rule(orgId, projectQ, NotificationEvent.RUN_FAILED, newChannel(orgId, true));

    assertThat(dispatchDirect(runFinished(orgId, projectP, "FAILED"), orgId)).isEmpty();
  }

  @Test
  void noMatchingRule_noDelivery() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    rule(orgId, null, NotificationEvent.RUN_SUCCEEDED, newChannel(orgId, true));

    assertThat(dispatchDirect(runFinished(orgId, projectId, "FAILED"), orgId)).isEmpty();
  }

  @Test
  void cancelledRun_noRuleEvent_noDelivery() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel = newChannel(orgId, true);
    rule(orgId, null, NotificationEvent.RUN_FAILED, channel);
    rule(orgId, null, NotificationEvent.RUN_SUCCEEDED, channel);

    assertThat(dispatchDirect(runFinished(orgId, projectId, "CANCELLED"), orgId)).isEmpty();
  }

  @Test
  void disabledChannel_noDelivery() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    rule(orgId, null, NotificationEvent.RUN_FAILED, newChannel(orgId, false));

    assertThat(dispatchDirect(runFinished(orgId, projectId, "FAILED"), orgId)).isEmpty();
  }

  @Test
  void channelFromOtherOrg_noDelivery() {
    String orgId = newOrg();
    String otherOrg = newOrg();
    String projectId = newProject(orgId);
    // The rule is in orgId but points at a channel of another org: the channel must not match.
    rule(orgId, null, NotificationEvent.RUN_FAILED, newChannel(otherOrg, true));

    assertThat(dispatchDirect(runFinished(orgId, projectId, "FAILED"), orgId)).isEmpty();
  }

  @Test
  void inviteCreated_noRuleMatching_noChannelDelivery() {
    String orgId = newOrg();
    rule(orgId, null, NotificationEvent.RUN_FAILED, newChannel(orgId, true));
    // No handler supports InviteCreated, so nothing is published at all.
    inviteHandler.enable(false);

    assertThat(dispatchDirect(inviteCreated(orgId), orgId)).isEmpty();
  }

  @Test
  void flagOff_noDelivery() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    rule(orgId, null, NotificationEvent.RUN_FAILED, newChannel(orgId, true));

    // The org is not allowed, so NOTIFICATIONS is off for it; only the sentinel org is on.
    assertThat(dispatchDirect(runFinished(orgId, projectId, "FAILED"))).isEmpty();
  }

  @Test
  void testNotification_disabledChannel_stillPublished() {
    String orgId = newOrg();
    String channel = newChannel(orgId, false);

    List<NotificationDeliveryJob> jobs = dispatchDirect(testNotification(orgId, channel), orgId);

    assertThat(jobs).extracting(NotificationDeliveryJob::channelId).containsExactly(channel);
  }

  @Test
  void testNotification_flagOff_noDelivery() {
    String orgId = newOrg();
    String channel = newChannel(orgId, true);

    // Only the sentinel org has NOTIFICATIONS on, so the test notification must be dropped by the
    // flag check, which runs before the TestNotification branch.
    assertThat(dispatchDirect(testNotification(orgId, channel))).isEmpty();
  }

  @Test
  void nullProjectId_doesNotMatchProjectRule() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String projectChannel = newChannel(orgId, true);
    String allChannel = newChannel(orgId, true);
    rule(orgId, projectId, NotificationEvent.RUN_FAILED, projectChannel);
    rule(orgId, null, NotificationEvent.RUN_FAILED, allChannel);

    assertThat(ruleMatcher.enabledChannelIds(orgId, NotificationEvent.RUN_FAILED, null))
        .containsExactly(allChannel);
  }

  @Test
  void dispatcherCatchesRuntimeException_loggedAndAcked() {
    String orgId = newOrg();
    inviteHandler.throwOnSupports(true);
    InviteCreated event = inviteCreated(orgId);

    // Must return normally: the listener acks, so a failed dispatch is dropped, not requeued.
    assertThat(dispatchDirect(event, orgId)).isEmpty();

    assertThat(errorLogs())
        .anySatisfy(entry -> {
          assertThat(entry.getFormattedMessage())
              .contains(event.id(), "InviteCreated", IllegalStateException.class.getName());
        });
  }

  @Test
  void publishFailureOnOneChannel_otherChannelStillPublished() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String failing = newChannel(orgId, true);
    String working = newChannel(orgId, true);
    rule(orgId, null, NotificationEvent.RUN_FAILED, failing);
    rule(orgId, null, NotificationEvent.RUN_FAILED, working);
    doThrow(new AmqpException("broker unavailable"))
        .when(rabbitTemplate)
        .convertAndSend(
            eq(""),
            eq(Queues.NOTIFICATIONS_DELIVER_QUEUE),
            argThat((Object job) ->
                job instanceof NotificationDeliveryJob d && failing.equals(d.channelId())));

    List<NotificationDeliveryJob> jobs =
        dispatchDirect(runFinished(orgId, projectId, "FAILED"), orgId);

    assertThat(jobs).extracting(NotificationDeliveryJob::channelId).containsExactly(working);
    // The per-channel log names the failing channel. Without the per-channel catch, the outer
    // catch logs "dispatch failed" with no channel, so this line is what catches that regression.
    assertThat(errorLogs())
        .anySatisfy(entry ->
            assertThat(entry.getFormattedMessage())
                .contains("notification publish failed", failing, "AmqpException"));
  }

  // ---- helpers -------------------------------------------------------------------------------

  private ch.qos.logback.classic.Logger dispatcherLogger() {
    return (Logger) org.slf4j.LoggerFactory.getLogger(NotificationDispatcher.class);
  }

  private List<ILoggingEvent> errorLogs() {
    return List.copyOf(log.list).stream().filter(entry -> entry.getLevel() == Level.ERROR).toList();
  }

  /**
   * The message and every throwable's class and message down the cause chain: the parts of a log
   * line a secret can sit in.
   */
  private static String renderedText(ILoggingEvent entry) {
    StringBuilder text = new StringBuilder(entry.getFormattedMessage());
    for (IThrowableProxy proxy = entry.getThrowableProxy();
        proxy != null;
        proxy = proxy.getCause()) {
      text.append(' ').append(proxy.getClassName()).append(' ').append(proxy.getMessage());
    }
    return text.toString();
  }

  private String newOrg() {
    long n = SEQUENCE.incrementAndGet();
    return orgs.saveAndFlush(
            new Organization(null, "github", "org-" + n, "org" + n, "Org " + n, false, null))
        .getId();
  }

  private String newProject(String orgId) {
    long n = SEQUENCE.incrementAndGet();
    return projects
        .saveAndFlush(
            new Project(
                null,
                orgId,
                "acme/petstore-" + n,
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                userId))
        .getId();
  }

  private String newChannel(String orgId, boolean enabled) {
    return channels
        .saveAndFlush(
            new NotificationChannel(
                null,
                orgId,
                NotificationChannelKind.EMAIL,
                "Team",
                "ciphertext-placeholder",
                enabled,
                userId))
        .getId();
  }

  private void rule(String orgId, String projectId, NotificationEvent event, String channelId) {
    rules.saveAndFlush(new NotificationRule(null, orgId, projectId, event, channelId));
  }

  private RunFinished runFinished(String orgId, String projectId, String status) {
    return new RunFinished(
        Ids.newUlid(),
        orgId,
        Instant.now(),
        Ids.newUlid(),
        projectId,
        "acme/petstore",
        null,
        status,
        "MANUAL",
        "1.2.0",
        1500L,
        null);
  }

  private TestNotification testNotification(String orgId, String channelId) {
    return new TestNotification(Ids.newUlid(), orgId, Instant.now(), channelId, userId);
  }

  private InviteCreated inviteCreated(String orgId) {
    return new InviteCreated(
        Ids.newUlid(),
        orgId,
        Instant.now(),
        Ids.newUlid(),
        "invitee@example.com",
        "MEMBER",
        userId,
        Instant.now().plus(Duration.ofDays(7)));
  }

  private static Message messageOf(DomainEvent event) {
    return MessageBuilder.withBody(DomainEventCodec.toJson(event).getBytes(UTF_8))
        .setContentType(MessageProperties.CONTENT_TYPE_JSON)
        .setMessageId(event.id())
        .setType(event.type())
        .build();
  }

  private void publishToBus(DomainEvent event) {
    rabbitTemplate.send(Queues.EVENTS_EXCHANGE, event.type(), messageOf(event));
  }

  /** Receives jobs from notifications.deliver until {@code count} have arrived. */
  private List<NotificationDeliveryJob> awaitJobs(int count) {
    List<NotificationDeliveryJob> jobs = new ArrayList<>();
    await()
        .atMost(RECEIVE)
        .until(() -> {
          Object next = rabbitTemplate.receiveAndConvert(Queues.NOTIFICATIONS_DELIVER_QUEUE, 200);
          if (next != null) {
            jobs.add((NotificationDeliveryJob) next);
          }
          return jobs.size() >= count;
        });
    return jobs;
  }

  /** The events have all been dispatched once their jobs are out, so nothing more may follow. */
  private void assertNoMoreJobs() {
    assertThat(rabbitTemplate.receiveAndConvert(Queues.NOTIFICATIONS_DELIVER_QUEUE, 500)).isNull();
  }

  /**
   * Dispatches {@code event} straight to the dispatcher, then a sentinel that always yields one
   * job, and returns the jobs that came before the sentinel's. Both publishes are sequential, from
   * this thread. RabbitMQ guarantees order only within one channel, and RabbitTemplate may send
   * each publish on a different cached channel, so the order here is what the broker delivers in
   * practice, not a formal guarantee. {@code allowedOrgs} are the orgs with NOTIFICATIONS on,
   * besides the sentinel's.
   */
  private List<NotificationDeliveryJob> dispatchDirect(DomainEvent event, String... allowedOrgs) {
    List<String> allowed = new ArrayList<>(List.of(allowedOrgs));
    allowed.add(SENTINEL_ORG);
    flags.allowOrgs(allowed.toArray(String[]::new));

    dispatcher.onEvent(messageOf(event));
    dispatcher.onEvent(messageOf(testNotification(SENTINEL_ORG, SENTINEL_CHANNEL)));

    List<NotificationDeliveryJob> jobs = new ArrayList<>();
    while (true) {
      NotificationDeliveryJob job =
          (NotificationDeliveryJob)
              rabbitTemplate.receiveAndConvert(Queues.NOTIFICATIONS_DELIVER_QUEUE, 5000);
      assertThat(job).as("a job after the sentinel was dispatched").isNotNull();
      if (SENTINEL_CHANNEL.equals(job.channelId())) {
        return jobs;
      }
      jobs.add(job);
    }
  }

  private int queueDepth(String queue) {
    return rabbitTemplate.execute(channel -> channel.queueDeclarePassive(queue).getMessageCount());
  }
}
