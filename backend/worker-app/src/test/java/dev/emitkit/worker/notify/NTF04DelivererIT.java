package dev.emitkit.worker.notify;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.GreenMailUtil;
import com.icegreen.greenmail.util.ServerSetup;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.messaging.NotificationDeliveryJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.NotificationChannel;
import dev.emitkit.domain.NotificationChannelKind;
import dev.emitkit.domain.NotificationChannelRepository;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationMute;
import dev.emitkit.domain.NotificationMuteRepository;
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
import dev.emitkit.worker.notify.NotificationTestSupport.ScriptedSender;
import jakarta.mail.Message;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

/**
 * NTF-04 delivery against real PostgreSQL, RabbitMQ and Redis, with GreenMail as the SMTP server.
 * Both listeners run. Tests that need a negative answer call the deliverer bean directly, which is
 * synchronous; positive cases publish jobs through the broker. Retries use the real 2 s route once
 * (see {@link #allRetriesFail_fourAttemptsTotal_thenLastErrorSet}); the 10 s and 60 s routes are
 * shortened by taking the parked job off its queue and republishing it. Same configuration as
 * {@link NTF04DispatcherIT}.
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
// Each class gets a fresh context: the containers below are per class, and a cached context would
// point at ports of containers that are already stopped.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NTF04DelivererIT {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.6-alpine");

  @Container @ServiceConnection
  static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

  @Container
  @ServiceConnection(name = "redis")
  static GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.10.3-alpine")).withExposedPorts(6379);

  /** The SMTP port is chosen before the context starts; GreenMail listens on it for the class. */
  static final int SMTP_PORT = freePort();

  static final GreenMail GREEN_MAIL =
      new GreenMail(new ServerSetup(SMTP_PORT, "localhost", ServerSetup.PROTOCOL_SMTP));

  static {
    GREEN_MAIL.start();
  }

  @DynamicPropertySource
  static void mailProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.mail.host", () -> "localhost");
    registry.add("spring.mail.port", () -> SMTP_PORT);
    // GreenMail offers STARTTLS with a certificate the client cannot validate, and JavaMail still
    // checks the chain under ssl.trust=*. Production keeps STARTTLS on (application.yml, checked by
    // productionMailSettings_areInApplicationYml); the tests run plain SMTP.
    registry.add("spring.mail.properties.mail.smtp.starttls.enable", () -> "false");
  }

  @AfterAll
  static void stopGreenMail() {
    GREEN_MAIL.stop();
  }

  private static final Duration RECEIVE = Duration.ofSeconds(5);
  private static final AtomicLong SEQUENCE = new AtomicLong();
  private static final String RETRY_2S = Queues.NOTIFICATIONS_RETRY_QUEUES.get(0);
  private static final String RETRY_10S = Queues.NOTIFICATIONS_RETRY_QUEUES.get(1);
  private static final String RETRY_60S = Queues.NOTIFICATIONS_RETRY_QUEUES.get(2);
  private static final List<String> NOTIFICATION_QUEUES =
      List.of(
          Queues.NOTIFICATIONS_DISPATCH_QUEUE,
          Queues.NOTIFICATIONS_DELIVER_QUEUE,
          RETRY_2S,
          RETRY_10S,
          RETRY_60S);

  @Autowired private RabbitTemplate rabbitTemplate;
  @Autowired private RabbitListenerEndpointRegistry registry;
  @Autowired private NotificationDeliverer deliverer;
  @Autowired private NotificationRuleRepository rules;
  @Autowired private NotificationChannelRepository channels;
  @Autowired private NotificationMuteRepository mutes;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private FlagSwitch flags;
  @Autowired private FakeInviteHandler inviteHandler;
  @Autowired private ScriptedSender slack;
  @Autowired private SecretCipher cipher;
  @Autowired private StringRedisTemplate redisTemplate;
  @Autowired private JdbcClient jdbc;
  @Autowired private TemplateEngine templateEngine;
  @Autowired private JavaMailSender mailSender;
  @Autowired private ApplicationContext context;

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private String userId;

  @BeforeEach
  void isolate() throws Exception {
    NotificationTestSupport.stopListenerIfPresent(registry, NotificationDeliverer.LISTENER_ID);
    NotificationTestSupport.stopListenerIfPresent(registry, NotificationDispatcher.LISTENER_ID);
    NotificationTestSupport.purgeQueues(rabbitTemplate, NOTIFICATION_QUEUES);
    NotificationTestSupport.startListenerIfPresent(registry, NotificationDispatcher.LISTENER_ID);
    NotificationTestSupport.startListenerIfPresent(registry, NotificationDeliverer.LISTENER_ID);
    jdbc.sql("DELETE FROM notification_mutes").update();
    jdbc.sql("DELETE FROM notification_rules").update();
    jdbc.sql("DELETE FROM notification_channels").update();
    flags.resetAll();
    inviteHandler.reset();
    slack.reset();
    GREEN_MAIL.purgeEmailFromAllMailboxes();

    long n = SEQUENCE.incrementAndGet();
    userId =
        users
            .saveAndFlush(new User(null, n, "user" + n, "User " + n, "owner" + n + "@x.test", "a"))
            .getId();
    log.start();
    delivererLogger().addAppender(log);
  }

  @AfterEach
  void detachLog() {
    delivererLogger().detachAppender(log);
    log.stop();
  }

  // ---- channel delivery through the broker ----------------------------------------------------

  @Test
  void emailChannel_sendsOneMessageToEachRecipient() throws Exception {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.EMAIL, true, "a@one.test,b@two.test");
    rule(orgId, null, NotificationEvent.RUN_FAILED, channel);
    flags.allowOrgs(orgId);

    publishToBus(runFinished(orgId, projectId, "FAILED"));

    // GreenMail keeps one copy per recipient mailbox. The copies share a Message-ID, so it was one
    // message to both recipients.
    awaitMails(2);
    MimeMessage[] copies = GREEN_MAIL.getReceivedMessages();
    assertThat(copies[0].getMessageID()).isEqualTo(copies[1].getMessageID());
    assertThat(recipientAddresses()).hasSize(4).containsOnly("a@one.test", "b@two.test");
    assertThat(channels.findById(channel).orElseThrow().getLastError()).isNull();
  }

  @Test
  void mutedUserRecipient_notSent_otherRecipientsStillSent() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String alice = newUser("alice@one.test");
    newUser("bob@two.test");
    mutes.saveAndFlush(new NotificationMute(alice, projectId));
    // The target spells the muted address in capitals: the match is case-insensitive.
    String channel =
        newChannel(orgId, NotificationChannelKind.EMAIL, true, "ALICE@one.test,bob@two.test");
    flags.allowOrgs(orgId);

    deliverer.onJob(job(runFinished(orgId, projectId, "FAILED"), channel, 0));

    awaitMails(1);
    assertThat(recipientAddresses()).containsExactly("bob@two.test");
  }

  @Test
  void mutedProject_onlyForThatUser() {
    String orgId = newOrg();
    String muted = newProject(orgId);
    String other = newProject(orgId);
    String alice = newUser("alice@one.test");
    mutes.saveAndFlush(new NotificationMute(alice, muted));
    String channel = newChannel(orgId, NotificationChannelKind.EMAIL, true, "alice@one.test");
    flags.allowOrgs(orgId);

    deliverer.onJob(job(runFinished(orgId, muted, "FAILED"), channel, 0));
    assertThat(GREEN_MAIL.getReceivedMessages()).isEmpty();
    assertThat(delivererErrors()).isEmpty();

    deliverer.onJob(job(runFinished(orgId, other, "FAILED"), channel, 0));
    awaitMails(1);
    assertThat(recipientAddresses()).containsExactly("alice@one.test");
  }

  @Test
  void redeliveredEvent_sentOnce() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel = newChannel(orgId, NotificationChannelKind.EMAIL, true, "a@one.test");
    rule(orgId, null, NotificationEvent.RUN_FAILED, channel);
    flags.allowOrgs(orgId);
    RunFinished event = runFinished(orgId, projectId, "FAILED");

    // The same envelope arrives twice, as a redelivery would.
    publishToBus(event);
    publishToBus(event);

    awaitMails(1);
    await()
        .during(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(3))
        .until(() -> mailCount() == 1);
  }

  @Test
  void transientFailure_retriedOnRetryQueue_thenSucceeds_clearsLastError() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T1");
    setLastError(channel, "PermanentSendException: earlier failure");
    flags.allowOrgs(orgId);
    slack.failOnce(new TransientSendException("fake transient"));

    publishJob(job(runFinished(orgId, projectId, "FAILED"), channel, 0));

    // Real 2 s route: the parked job comes back to notifications.deliver by itself.
    await().atMost(RECEIVE).until(() -> slack.calls().size() == 2);
    await()
        .atMost(RECEIVE)
        .until(() -> channels.findById(channel).orElseThrow().getLastError() == null);
    assertThat(channels.findById(channel).orElseThrow().getLastErrorAt()).isNull();
  }

  @Test
  void allRetriesFail_fourAttemptsTotal_thenLastErrorSet() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T2");
    flags.allowOrgs(orgId);
    slack.failAlways(new TransientSendException("fake transient"));

    publishJob(job(runFinished(orgId, projectId, "FAILED"), channel, 0));
    // Attempt 1 fails; the real 2 s route brings attempt 2 back. The 10 s and 60 s parks are
    // taken off their queues and republished, so the test does not wait out their TTLs.
    NotificationDeliveryJob parked10 = takeParked(RETRY_10S);
    assertThat(parked10.failedAttempts()).isEqualTo(2);
    publishJob(parked10);
    NotificationDeliveryJob parked60 = takeParked(RETRY_60S);
    assertThat(parked60.failedAttempts()).isEqualTo(3);
    publishJob(parked60);

    await()
        .atMost(RECEIVE)
        .until(() -> channels.findById(channel).orElseThrow().getLastError() != null);
    assertThat(slack.calls()).hasSize(4);
    var stored = channels.findById(channel).orElseThrow();
    assertThat(stored.getLastError()).isEqualTo("TransientSendException: fake transient");
    assertThat(stored.getLastErrorAt()).isNotNull();
    assertThat(stored.getLastError()).doesNotContain("https://");
    assertThat(queueDepth(RETRY_2S) + queueDepth(RETRY_10S) + queueDepth(RETRY_60S)).isZero();
  }

  @Test
  void permanentFailure_singleAttempt_lastErrorSet() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T3");
    flags.allowOrgs(orgId);
    slack.failAlways(new PermanentSendException("fake permanent"));

    publishJob(job(runFinished(orgId, projectId, "FAILED"), channel, 0));

    await()
        .atMost(RECEIVE)
        .until(() -> channels.findById(channel).orElseThrow().getLastError() != null);
    var stored = channels.findById(channel).orElseThrow();
    assertThat(stored.getLastError()).isEqualTo("PermanentSendException: fake permanent");
    assertThat(stored.getLastErrorAt()).isNotNull();
    assertThat(slack.calls()).hasSize(1);
    assertThat(queueDepth(RETRY_2S) + queueDepth(RETRY_10S) + queueDepth(RETRY_60S)).isZero();
  }

  @Test
  void longErrorText_storedCutTo1000Characters() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T10");
    flags.allowOrgs(orgId);
    slack.failAlways(new PermanentSendException("x".repeat(2_000)));

    deliverer.onJob(job(runFinished(orgId, projectId, "FAILED"), channel, 0));

    String stored = channels.findById(channel).orElseThrow().getLastError();
    assertThat(stored).hasSize(1_000).startsWith("PermanentSendException: xxx");
  }

  @Test
  void notificationsOff_noSendNoRetry_atAttemptZeroAndOne() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T8");
    // No allowOrgs call: NOTIFICATIONS is off for the org. The channel itself is enabled.
    RunFinished event = runFinished(orgId, projectId, "FAILED");

    deliverer.onJob(job(event, channel, 0));
    deliverer.onJob(job(event, channel, 1));

    assertThat(slack.calls()).isEmpty();
    assertThat(queueDepth(RETRY_2S) + queueDepth(RETRY_10S) + queueDepth(RETRY_60S)).isZero();
    assertThat(channels.findById(channel).orElseThrow().getLastError()).isNull();
  }

  @Test
  void retryJob_redeliveredChannelJob_sentOnce_parksAtMostOneRetry() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T11");
    flags.allowOrgs(orgId);
    slack.failAlways(new TransientSendException("fake transient"));
    NotificationDeliveryJob retry = job(runFinished(orgId, projectId, "FAILED"), channel, 1);

    // The same retry arrives twice, as a redelivery after its send but before its ack.
    deliverer.onJob(retry);
    deliverer.onJob(retry);

    assertThat(slack.calls()).hasSize(1);
    NotificationDeliveryJob parked = takeParked(RETRY_10S);
    assertThat(parked.failedAttempts()).isEqualTo(2);
    assertThat(queueDepth(RETRY_2S) + queueDepth(RETRY_10S) + queueDepth(RETRY_60S)).isZero();
  }

  @Test
  void retryJob_redeliveredDirectJob_handlerCalledOnce_parksAtMostOneRetry() {
    String orgId = newOrg();
    inviteHandler.enable(true);
    inviteHandler.failAlways(new TransientSendException("fake transient"));
    NotificationDeliveryJob retry =
        new NotificationDeliveryJob(DomainEventCodec.toJson(inviteCreated(orgId)), null, 1);

    deliverer.onJob(retry);
    deliverer.onJob(retry);

    assertThat(inviteHandler.sendCount()).isEqualTo(1);
    NotificationDeliveryJob parked = takeParked(RETRY_10S);
    assertThat(parked.failedAttempts()).isEqualTo(2);
    assertThat(queueDepth(RETRY_2S) + queueDepth(RETRY_10S) + queueDepth(RETRY_60S)).isZero();
  }

  @Test
  void lastError_neverContainsTarget() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String target = "https://hooks.example.test/SECRET-TOKEN-123";
    String channel = newChannel(orgId, NotificationChannelKind.SLACK, true, target);
    flags.allowOrgs(orgId);
    RunFinished event = runFinished(orgId, projectId, "FAILED");

    // An unexpected exception on the last attempt: only its class name may be stored.
    slack.failAlways(new IllegalStateException("boom " + target));
    deliverer.onJob(job(event, channel, 3));
    assertThat(channels.findById(channel).orElseThrow().getLastError())
        .isEqualTo("IllegalStateException");

    // A permanent failure that quotes a URL: the URL is redacted and the target never appears.
    slack.failAlways(new PermanentSendException("rejected at https://hooks.example.test/other"));
    deliverer.onJob(job(event, channel, 0));
    String stored = channels.findById(channel).orElseThrow().getLastError();
    assertThat(stored).isEqualTo("PermanentSendException: rejected at [redacted]");

    assertThat(stored).doesNotContain("SECRET", "https://", target);
    // The final failures are logged (a WARN per job), so the check below cannot pass vacuously.
    assertThat(delivererErrorsAndWarnings()).isNotEmpty();
    assertThat(delivererErrorsAndWarnings())
        .allSatisfy(entry ->
            assertThat(NotificationTestSupport.renderedText(entry))
                .doesNotContain("SECRET", target));
  }

  @Test
  void disabledMidFlight_noSend() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T4");
    flags.allowOrgs(orgId);
    NotificationChannel row = channels.findById(channel).orElseThrow();
    row.setEnabled(false);
    channels.saveAndFlush(row);

    deliverer.onJob(job(runFinished(orgId, projectId, "FAILED"), channel, 0));

    assertThat(slack.calls()).isEmpty();
    assertThat(channels.findById(channel).orElseThrow().getLastError()).isNull();
  }

  @Test
  void noSenderForKind_warnAndAck() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    // No sender is registered for DISCORD until NTF-05.
    String channel =
        newChannel(orgId, NotificationChannelKind.DISCORD, true, "https://discord.example.test/x");
    flags.allowOrgs(orgId);

    deliverer.onJob(job(runFinished(orgId, projectId, "FAILED"), channel, 0));

    assertThat(delivererWarnings())
        .anySatisfy(entry -> assertThat(entry.getFormattedMessage()).contains(channel));
    assertThat(delivererErrors()).isEmpty();
    assertThat(channels.findById(channel).orElseThrow().getLastError()).isNull();
  }

  @Test
  void emailTemplate_rendersTitleBodyAndLink() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel = newChannel(orgId, NotificationChannelKind.EMAIL, true, "a@one.test");
    flags.allowOrgs(orgId);
    RunFinished event = runFinished(orgId, projectId, "FAILED");

    deliverer.onJob(job(event, channel, 0));

    awaitMails(1);
    String body = GreenMailUtil.getBody(GREEN_MAIL.getReceivedMessages()[0]);
    assertThat(body)
        .contains("Run failed: acme/petstore")
        .contains("v1.2.0")
        .contains("href=\"http://localhost:5173/runs/" + event.runId() + "\"");
  }

  @Test
  void subjectWithLineBreak_isSanitised() throws Exception {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel = newChannel(orgId, NotificationChannelKind.EMAIL, true, "a@one.test");
    flags.allowOrgs(orgId);
    RunFinished event =
        new RunFinished(
            Ids.newUlid(),
            orgId,
            Instant.now(),
            Ids.newUlid(),
            projectId,
            "acme/petstore\r\nBcc: x@evil.test",
            null,
            "FAILED",
            "MANUAL",
            "1.2.0",
            1500L,
            null);

    deliverer.onJob(job(event, channel, 0));

    awaitMails(1);
    MimeMessage mail = GREEN_MAIL.getReceivedMessages()[0];
    assertThat(mail.getHeader("Bcc")).isNull();
    assertThat(mail.getHeader("Subject")).hasSize(1);
    assertThat(mail.getHeader("Subject")[0])
        .doesNotContain("\r", "\n")
        .contains("Bcc: x@evil.test");
  }

  @Test
  void claimHeldByAnotherDelivery_noSend() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T5");
    flags.allowOrgs(orgId);
    RunFinished event = runFinished(orgId, projectId, "FAILED");
    redisTemplate.opsForValue().set(claimKey(event, channel), "1");

    deliverer.onJob(job(event, channel, 0));

    assertThat(slack.calls()).isEmpty();
    assertThat(delivererErrors()).isEmpty();
  }

  // ---- test notifications ----------------------------------------------------------------------

  @Test
  void testNotification_disabledChannel_stillSent() {
    String orgId = newOrg();
    String channel = newChannel(orgId, NotificationChannelKind.EMAIL, false, "a@one.test");
    flags.allowOrgs(orgId);

    publishJob(new NotificationDeliveryJob(testJson(orgId, channel), channel, 0));

    awaitMails(1);
    String body = GreenMailUtil.getBody(GREEN_MAIL.getReceivedMessages()[0]);
    assertThat(body).contains("Test notification");
    // A test notification has no link (R12), so the template leaves the anchor out.
    assertThat(body).doesNotContain("href=");
  }

  @Test
  void testNotification_channelOfAnotherOrg_notSent() {
    String orgId = newOrg();
    String otherOrg = newOrg();
    String channel =
        newChannel(otherOrg, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T6");
    flags.allowOrgs(orgId);

    deliverer.onJob(new NotificationDeliveryJob(testJson(orgId, channel), channel, 0));

    assertThat(slack.calls()).isEmpty();
  }

  // ---- direct jobs ----------------------------------------------------------------------------

  @Test
  void directJob_callsHandlerOnce_redeliveryClaimed() {
    String orgId = newOrg();
    inviteHandler.enable(true);
    InviteCreated event = inviteCreated(orgId);

    publishJob(new NotificationDeliveryJob(DomainEventCodec.toJson(event), null, 0));
    publishJob(new NotificationDeliveryJob(DomainEventCodec.toJson(event), null, 0));

    await().atMost(RECEIVE).until(() -> inviteHandler.sendCount() == 1);
    await()
        .during(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(3))
        .until(() -> inviteHandler.sendCount() == 1);
  }

  @Test
  void directJob_transientFailure_retriedThenSucceeds() {
    String orgId = newOrg();
    inviteHandler.enable(true);
    inviteHandler.failOnce(new TransientSendException("fake transient"));

    publishJob(new NotificationDeliveryJob(DomainEventCodec.toJson(inviteCreated(orgId)), null, 0));

    await().atMost(RECEIVE).until(() -> inviteHandler.sendCount() == 2);
    await()
        .during(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(3))
        .until(() -> inviteHandler.sendCount() == 2);
    assertThat(delivererErrors()).isEmpty();
  }

  @Test
  void directJob_allRetriesFail_fourAttempts_warnNoChannelWrite() {
    String orgId = newOrg();
    InviteCreated event = inviteCreated(orgId);
    inviteHandler.enable(true);
    inviteHandler.failAlways(new TransientSendException("fake transient"));

    publishJob(new NotificationDeliveryJob(DomainEventCodec.toJson(event), null, 0));
    NotificationDeliveryJob parked10 = takeParked(RETRY_10S);
    assertThat(parked10.failedAttempts()).isEqualTo(2);
    publishJob(parked10);
    NotificationDeliveryJob parked60 = takeParked(RETRY_60S);
    assertThat(parked60.failedAttempts()).isEqualTo(3);
    publishJob(parked60);

    await().atMost(RECEIVE).until(() -> inviteHandler.sendCount() == 4);
    await()
        .atMost(RECEIVE)
        .until(() ->
            delivererWarnings().stream()
                .anyMatch(entry -> entry.getFormattedMessage().contains(event.id())));
    assertThat(delivererWarnings())
        .anySatisfy(entry ->
            assertThat(entry.getFormattedMessage())
                .contains(event.id(), "InviteCreated", "TransientSendException"));
    assertThat(delivererErrors()).isEmpty();
  }

  // ---- decode, convert and retry plumbing ----------------------------------------------------

  @Test
  void unreadableEvent_loggedAndAcked() {
    deliverer.onJob(new NotificationDeliveryJob("{not json", "some-channel", 0));

    assertThat(delivererWarnings()).isNotEmpty();
    assertThat(slack.calls()).isEmpty();
    assertThat(GREEN_MAIL.getReceivedMessages()).isEmpty();
  }

  @Test
  void decryptFailure_retriedWithoutSend() {
    String orgId = newOrg();
    String projectId = newProject(orgId);
    String channel =
        newChannel(orgId, NotificationChannelKind.SLACK, true, "https://hooks.example.test/T7");
    jdbc.sql("UPDATE notification_channels SET target_enc = 'not-a-ciphertext' WHERE id = :id")
        .param("id", channel)
        .update();
    flags.allowOrgs(orgId);

    deliverer.onJob(job(runFinished(orgId, projectId, "FAILED"), channel, 0));

    // Nothing was sent. The job is parked on the 2 s queue with one failed attempt.
    NotificationDeliveryJob parked = takeParked(RETRY_2S);
    assertThat(parked.failedAttempts()).isEqualTo(1);
    assertThat(slack.calls()).isEmpty();
    assertThat(channels.findById(channel).orElseThrow().getLastError()).isNull();
  }

  @Test
  void messageNotConvertible_droppedNotRequeued_bodyNeverLogged() {
    String marker = "unconvertible-body-marker";
    // Over 50 bytes, with the marker inside eventJson, where a logged body would show it. The
    // failedAttempts value is not a number, so the JSON converter rejects the message.
    String body =
        "{\"eventJson\":\"" + marker + "-" + "x".repeat(60) + "\",\"failedAttempts\":\"nope\"";
    assertThat(body.getBytes(UTF_8).length).isGreaterThan(50);
    // The root logger, not the deliverer's: a rejected message never reaches the deliverer.
    ListAppender<ILoggingEvent> rootLog = new ListAppender<>();
    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    rootLog.start();
    root.addAppender(rootLog);
    try {
      rabbitTemplate.send(
          Queues.NOTIFICATIONS_DELIVER_QUEUE,
          MessageBuilder.withBody(body.getBytes(UTF_8))
              .setContentType(MessageProperties.CONTENT_TYPE_JSON)
              .setMessageId("msg-unconvertible")
              .build());

      // Dropped: the queue empties and stays empty, rather than being redelivered forever.
      await().atMost(RECEIVE).until(() -> queueDepth(Queues.NOTIFICATIONS_DELIVER_QUEUE) == 0);
      await()
          .during(Duration.ofSeconds(1))
          .atMost(Duration.ofSeconds(3))
          .until(() -> queueDepth(Queues.NOTIFICATIONS_DELIVER_QUEUE) == 0);
      assertThat(slack.calls()).isEmpty();
      // The conversion path really ran, so the check below is not vacuous.
      assertThat(List.copyOf(rootLog.list))
          .anySatisfy(entry ->
              assertThat(NotificationTestSupport.renderedText(entry))
                  .contains("MessageConversionException"));
      // No log line, cause chain included, carries the body.
      assertThat(List.copyOf(rootLog.list))
          .allSatisfy(entry ->
              assertThat(NotificationTestSupport.renderedText(entry)).doesNotContain(marker));
    } finally {
      root.detachAppender(rootLog);
      rootLog.stop();
    }
  }

  // ---- email, template and context ------------------------------------------------------------

  @Test
  void smtpAuthFailure_permanent_noRetry() {
    // A sender with the wrong password, against the same GreenMail.
    GREEN_MAIL.setUser("emitkit", "correct-password");
    var sender = new org.springframework.mail.javamail.JavaMailSenderImpl();
    sender.setHost("localhost");
    sender.setPort(SMTP_PORT);
    sender.setUsername("emitkit");
    sender.setPassword("wrong-password");
    sender.getJavaMailProperties().put("mail.smtp.auth", "true");
    sender.getJavaMailProperties().put("mail.smtp.starttls.enable", "false");
    EmailSender emailSender =
        new EmailSender(sender, templateEngine, "EmitKit <no-reply@emitkit.local>");

    assertThatThrownBy(() -> emailSender.sendHtml(List.of("a@one.test"), "subject", "<p>x</p>"))
        .isInstanceOf(PermanentSendException.class)
        .hasMessage("SMTP authentication failed");
  }

  @Test
  void partialRefusal_otherRecipientsEachGetOneMail_permanentNoRetry() throws Exception {
    // GreenMail accepts every recipient, so for this test the production sender is pointed at a
    // server that refuses one of them. The port is restored afterwards.
    JavaMailSenderImpl mail = (JavaMailSenderImpl) mailSender;
    int greenMailPort = mail.getPort();
    try (RefusingSmtpServer smtp = new RefusingSmtpServer(Set.of("refused@two.test"))) {
      mail.setPort(smtp.port());
      String orgId = newOrg();
      String projectId = newProject(orgId);
      String channel =
          newChannel(
              orgId,
              NotificationChannelKind.EMAIL,
              true,
              "kept@one.test,refused@two.test,kept2@two.test");
      rule(orgId, null, NotificationEvent.RUN_FAILED, channel);
      flags.allowOrgs(orgId);

      publishToBus(runFinished(orgId, projectId, "FAILED"));

      await()
          .atMost(RECEIVE)
          .until(() -> channels.findById(channel).orElseThrow().getLastError() != null);
      assertThat(channels.findById(channel).orElseThrow().getLastError())
          .isEqualTo("PermanentSendException: some recipients were rejected by the mail server");
      // One message, accepted for both kept addresses: each got exactly one copy. The refused
      // address got none.
      assertThat(smtp.deliveries()).containsExactly(List.of("kept@one.test", "kept2@two.test"));
      assertThat(queueDepth(RETRY_2S) + queueDepth(RETRY_10S) + queueDepth(RETRY_60S)).isZero();
    } finally {
      mail.setPort(greenMailPort);
    }
  }

  @Test
  void emailTemplate_escapesTitle() {
    var ctx = new Context();
    ctx.setVariable("title", "<script>alert(1)</script>");
    ctx.setVariable("body", "body");
    ctx.setVariable("link", "http://localhost:5173/runs/1");

    String html = templateEngine.process("notifications/event-email", ctx);

    assertThat(html)
        .doesNotContain("<script>alert(1)</script>")
        .contains("&lt;script&gt;alert(1)&lt;/script&gt;");
  }

  @Test
  void productionMailSettings_areInApplicationYml() throws Exception {
    // The context above runs without STARTTLS, so the production value is read from the file.
    YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new ClassPathResource("application.yml"));
    Properties properties = yaml.getObject();

    assertThat(properties.getProperty("spring.mail.properties.mail.smtp.starttls.enable"))
        .isEqualTo("true");
    assertThat(properties.getProperty("spring.mail.properties.mail.smtp.connectiontimeout"))
        .isEqualTo("10000");
    // R17: longer than the others, because it also covers the wait for the reply after the body.
    assertThat(properties.getProperty("spring.mail.properties.mail.smtp.timeout"))
        .isEqualTo("60000");
    assertThat(properties.getProperty("spring.mail.properties.mail.smtp.writetimeout"))
        .isEqualTo("10000");
    // R18: a refused recipient must not stop the others.
    assertThat(properties.getProperty("spring.mail.properties.mail.smtp.sendpartial"))
        .isEqualTo("true");
  }

  @Test
  void workerContext_isNotWeb() {
    assertThat(context).isNotInstanceOf(WebApplicationContext.class);
    assertThat(context.getBeanNamesForType(TemplateEngine.class)).isNotEmpty();
  }

  // ---- helpers --------------------------------------------------------------------------------

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new IllegalStateException("no free port for GreenMail", e);
    }
  }

  private ch.qos.logback.classic.Logger delivererLogger() {
    return (Logger) LoggerFactory.getLogger(NotificationDeliverer.class);
  }

  private List<ILoggingEvent> delivererErrors() {
    return delivererLogs(Level.ERROR);
  }

  private List<ILoggingEvent> delivererWarnings() {
    return delivererLogs(Level.WARN);
  }

  private List<ILoggingEvent> delivererErrorsAndWarnings() {
    return log.list.stream()
        .filter(entry -> entry.getLevel().isGreaterOrEqual(Level.WARN))
        .toList();
  }

  private List<ILoggingEvent> delivererLogs(Level level) {
    return List.copyOf(log.list).stream().filter(entry -> entry.getLevel() == level).toList();
  }

  private int mailCount() {
    return GREEN_MAIL.getReceivedMessages().length;
  }

  private void awaitMails(int count) {
    await().atMost(RECEIVE).until(() -> mailCount() >= count);
    assertThat(mailCount()).isEqualTo(count);
  }

  private List<String> recipientAddresses() {
    List<String> addresses = new ArrayList<>();
    for (MimeMessage mail : GREEN_MAIL.getReceivedMessages()) {
      try {
        for (var address : mail.getRecipients(Message.RecipientType.TO)) {
          addresses.add(address.toString());
        }
      } catch (jakarta.mail.MessagingException e) {
        throw new IllegalStateException("unreadable test mail", e);
      }
    }
    return addresses;
  }

  private String claimKey(DomainEvent event, String channelId) {
    return "emitkit:notif:claim:" + event.id() + ":" + channelId;
  }

  private void setLastError(String channelId, String message) {
    var row = channels.findById(channelId).orElseThrow();
    row.recordError(message, Instant.now());
    channels.saveAndFlush(row);
  }

  private NotificationDeliveryJob job(DomainEvent event, String channelId, int failedAttempts) {
    return new NotificationDeliveryJob(DomainEventCodec.toJson(event), channelId, failedAttempts);
  }

  private String testJson(String orgId, String channelId) {
    return DomainEventCodec.toJson(
        new TestNotification(Ids.newUlid(), orgId, Instant.now(), channelId, userId));
  }

  private void publishJob(NotificationDeliveryJob job) {
    rabbitTemplate.convertAndSend("", Queues.NOTIFICATIONS_DELIVER_QUEUE, job);
  }

  private void publishToBus(DomainEvent event) {
    rabbitTemplate.send(
        Queues.EVENTS_EXCHANGE,
        event.type(),
        MessageBuilder.withBody(DomainEventCodec.toJson(event).getBytes(UTF_8))
            .setContentType(MessageProperties.CONTENT_TYPE_JSON)
            .setMessageId(event.id())
            .build());
  }

  /** Takes one parked job off a retry queue, without waiting for its TTL. */
  private NotificationDeliveryJob takeParked(String queue) {
    Object job = rabbitTemplate.receiveAndConvert(queue, RECEIVE.toMillis());
    assertThat(job).as("a job parked on " + queue).isNotNull();
    return (NotificationDeliveryJob) job;
  }

  private int queueDepth(String queue) {
    return rabbitTemplate.execute(channel -> channel.queueDeclarePassive(queue).getMessageCount());
  }

  private String newUser(String email) {
    long n = SEQUENCE.incrementAndGet();
    return users.saveAndFlush(new User(null, n, "user" + n, "User " + n, email, "a")).getId();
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

  /** Creates a channel whose target is encrypted against its own id, as the API does. */
  private String newChannel(
      String orgId, NotificationChannelKind kind, boolean enabled, String target) {
    String id = Ids.newUlid();
    String encrypted =
        cipher.encrypt(target, new SecretContext("notification_channels", "target_enc", id));
    return channels
        .saveAndFlush(new NotificationChannel(id, orgId, kind, "Team", encrypted, enabled, userId))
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
}
