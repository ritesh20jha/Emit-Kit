package dev.emitkit.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishCredential;
import dev.emitkit.domain.PublishCredentialRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.domain.storage.ArtifactStorage;
import dev.emitkit.vcs.VcsProvider;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    classes = WorkerApplication.class,
    properties = {
      "emitkit.publish.sandbox.enabled=true",
      "emitkit.publish.sandbox.network=emitkit-publish",
      "emitkit.vault.cipher=local",
      "spring.flyway.enabled=true",
      // With runc the startup check never reads the daemon, so no sandbox daemon is needed.
      "emitkit.sandbox.runtime=runc"
    })
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(classMode = ClassMode.AFTER_CLASS)
class PublishWorkerBootWiringIT {

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6-alpine");

  @Container @ServiceConnection
  static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:8.10.3-alpine")).withExposedPorts(6379);

  private static final Duration DEADLINE = Duration.ofSeconds(60);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final AtomicLong SEQUENCE = new AtomicLong();

  @Autowired private ApplicationContext context;
  @Autowired private RabbitTemplate rabbit;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private SpecSourceRepository sources;
  @Autowired private PublishCredentialRepository credentials;
  @Autowired private ProjectPublishTargetRepository targets;
  @Autowired private PublishJobRecordRepository jobs;

  /** The log the publish job is stored as. The real store is not needed to prove the flow. */
  @MockitoBean private ArtifactStorage storage;

  @Test
  void contextLoadsWithPublishOnAndPipelineOff() {
    assertThat(context.getBean(VcsProvider.class)).isNotNull();
    // The listener is package-private in the publish package, so look it up by bean name.
    assertThat(context.getBean("publishJobListener")).isNotNull();
  }

  /**
   * The real listener consumes an unknown job and acks it, then a queued job that fails before the
   * sandbox ends FAILED in Postgres. Nothing else publishes in this context, so the ack count
   * starts at zero.
   */
  @Test
  void publishJobs_areAcked_andPermanentFailuresEndFailed() throws Exception {
    var log = attachLog();
    try {
      long acksBefore = acksOf(Queues.PUBLISH_QUEUE);
      send("unknown-job");

      await().atMost(DEADLINE).until(() -> warned(log, "unknown-job"));
      await()
          .atMost(DEADLINE)
          .until(() -> readyMessages() == 0 && acksOf(Queues.PUBLISH_QUEUE) > acksBefore);

      Seed seed = seedPublishJob();
      send(seed.jobId());

      await().atMost(DEADLINE).until(() -> statusOf(seed.jobId()) == PublishJobStatus.FAILED);
      PublishJobRecord job = jobs.findById(seed.jobId()).orElseThrow();
      assertThat(job.getRegistryUrl()).isNull();
      assertThat(job.getLogRef())
          .isEqualTo("publish-logs/" + seed.orgId() + "/" + seed.jobId() + ".log");
      verify(storage).put(eq(job.getLogRef()), any(Path.class));
    } finally {
      detachLog(log);
    }
  }

  private void send(String jobId) {
    rabbit.convertAndSend(
        Queues.PUBLISH_EXCHANGE, Queues.PUBLISH_ROUTING_KEY, new PublishJob(jobId, 1));
  }

  private PublishJobStatus statusOf(String jobId) {
    return jobs.findById(jobId).map(PublishJobRecord::getStatus).orElse(null);
  }

  /** The job's project, source, credential and target, in one org, with a registry mismatch. */
  private Seed seedPublishJob() {
    long n = SEQUENCE.incrementAndGet();
    User creator =
        users.saveAndFlush(
            new User(null, n, "user" + n, "User " + n, "user" + n + "@example.com", "https://a"));
    Organization org =
        orgs.saveAndFlush(
            new Organization(null, "github", "org-" + n, "org" + n, "Org " + n, false, null));
    Project project =
        projects.saveAndFlush(
            new Project(
                null,
                org.getId(),
                "acme/publish-" + n,
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                creator.getId()));
    ProjectConfig config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, creator.getId()));
    GenerationRun run =
        runs.saveAndFlush(
            new GenerationRun(
                null, project.getId(), config.getId(), RunTrigger.MANUAL, false, Instant.now()));
    SpecSource source = sources.findDefault(project.getId()).orElseThrow();
    // A PyPI credential for a TypeScript target: the planner rejects it before any sandbox runs.
    PublishCredential credential =
        credentials.saveAndFlush(
            new PublishCredential(
                null,
                org.getId(),
                PublishRegistry.PYPI,
                "pypi-" + n,
                "cipher-text",
                "{}",
                creator.getId()));
    ProjectPublishTarget target =
        targets.saveAndFlush(
            new ProjectPublishTarget(
                null,
                project.getId(),
                source.getId(),
                PublishGenerator.TYPESCRIPT,
                credential.getId(),
                PublishMode.ON_MERGE));
    PublishJobRecord job =
        jobs.saveAndFlush(new PublishJobRecord(null, run.getId(), target.getId()));
    return new Seed(org.getId(), job.getId());
  }

  private record Seed(String orgId, String jobId) {}

  private long readyMessages() {
    return rabbit.execute(
        channel -> channel.queueDeclarePassive(Queues.PUBLISH_QUEUE).getMessageCount());
  }

  /** The acks the broker has counted on a queue. Its statistics lag by a few seconds. */
  private static long acksOf(String queue) throws IOException, InterruptedException {
    String credentials = RABBIT.getAdminUsername() + ":" + RABBIT.getAdminPassword();
    var request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://"
                        + RABBIT.getHost()
                        + ":"
                        + RABBIT.getHttpPort()
                        + "/api/queues/%2F/"
                        + queue))
            .header(
                "Authorization",
                "Basic "
                    + Base64.getEncoder()
                        .encodeToString(credentials.getBytes(StandardCharsets.UTF_8)))
            .GET()
            .build();
    String body = HTTP.send(request, HttpResponse.BodyHandlers.ofString()).body();
    return JSON.readTree(body).path("message_stats").path("ack").asLong(0);
  }

  private static ListAppender<ILoggingEvent> attachLog() {
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    root().addAppender(appender);
    return appender;
  }

  private static void detachLog(ListAppender<ILoggingEvent> appender) {
    root().detachAppender(appender);
    appender.stop();
  }

  private static boolean warned(ListAppender<ILoggingEvent> appender, String fragment) {
    synchronized (appender) {
      return appender.list.stream()
          .anyMatch(e -> e.getLevel() == Level.WARN && e.getFormattedMessage().contains(fragment));
    }
  }

  private static Logger root() {
    return (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  }
}
