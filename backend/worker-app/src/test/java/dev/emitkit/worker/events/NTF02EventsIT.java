package dev.emitkit.worker.events;

import static dev.emitkit.domain.StepName.LINT_SPEC;
import static dev.emitkit.domain.StepName.SYNTAX_CHECK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;

import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.messaging.ControlMessage;
import dev.emitkit.common.messaging.GenerationJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutboxEvent;
import dev.emitkit.domain.OutboxEventRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.worker.logs.RunLoggerFactory;
import dev.emitkit.worker.messaging.WorkerProperties;
import dev.emitkit.worker.pipeline.CancellationRegistry;
import dev.emitkit.worker.pipeline.PipelineRunner;
import dev.emitkit.worker.pipeline.PipelineStep;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.StepResult;
import dev.emitkit.worker.pipeline.StepTimings;
import dev.emitkit.worker.steps.CalcVersionStep;
import dev.emitkit.worker.steps.FinalizeStep;
import dev.emitkit.worker.steps.RunGeneratorsStep;
import dev.emitkit.worker.steps.WorkDir;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The worker's RunFinished events (NTF-02), each read from the outbox after its terminal write. The
 * job listener, control listener and retry router run against RabbitMQ, with PostgreSQL and Redis
 * behind them, and the pipeline steps are fakes except FINALIZE.
 */
@SpringBootTest(
    classes = NTF02EventsIT.TestApp.class,
    properties = {
      "spring.jpa.hibernate.ddl-auto=validate",
      "spring.flyway.enabled=true",
      "emitkit.vault.cipher=local",
      "emitkit.worker.pipeline.enabled=true",
      "emitkit.worker.retry-ttls=200ms,200ms,200ms"
    })
@Testcontainers
@DirtiesContext(classMode = ClassMode.AFTER_CLASS)
class NTF02EventsIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant EPOCH = Instant.parse("2026-11-01T10:00:00Z");
  private static final String SDK_VERSION = "1.2.0";
  private static final AtomicLong SEQUENCE = new AtomicLong();
  private static final Duration POLL = Duration.ofMillis(50);

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6-alpine");

  @Container @ServiceConnection
  static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:8.10.3-alpine")).withExposedPorts(6379);

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private OutboxEventRepository outbox;
  @Autowired private RabbitTemplate rabbit;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PipelineRunner runner;
  @Autowired private Fakes fakes;

  private String orgId;
  private String projectId;
  private String configId;
  private String repo;
  private String runId;
  private int previewPr = 40;

  @BeforeEach
  void seed() {
    long n = SEQUENCE.incrementAndGet();
    fakes.reset();
    outbox.deleteAll();
    User creator =
        users.saveAndFlush(
            new User(null, n, "user" + n, "User " + n, "user" + n + "@example.com", "https://a"));
    Organization org =
        orgs.saveAndFlush(
            new Organization(null, "github", "org-" + n, "org" + n, "Org " + n, false, null));
    repo = "acme/PetStore-" + n;
    Project project =
        projects.saveAndFlush(
            new Project(
                null,
                org.getId(),
                repo,
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                creator.getId()));
    ProjectConfig config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, creator.getId()));
    orgId = org.getId();
    projectId = project.getId();
    configId = config.getId();
    runId = newRun(RunTrigger.MANUAL).getId();
  }

  @Test
  void finalizeSuccess_publishesRunFinishedSuccess_inSameTransaction() {
    publish(new GenerationJob(runId, 0));

    awaitTerminal();
    GenerationRun run = reload();
    assertThat(run.getStatus()).isEqualTo(RunStatus.SUCCESS);
    long expectedDuration = Duration.between(run.getStartedAt(), run.getFinishedAt()).toMillis();

    assertThat(runFinishedFor(runId))
        .singleElement()
        .satisfies(event -> {
          assertThat(event.get("type").asString()).isEqualTo("RunFinished");
          assertThat(event.get("orgId").asString()).isEqualTo(orgId);
          JsonNode data = event.get("data");
          assertThat(data.get("status").asString()).isEqualTo("SUCCESS");
          assertThat(data.get("trigger").asString()).isEqualTo("MANUAL");
          assertThat(data.get("projectId").asString()).isEqualTo(projectId);
          assertThat(data.get("repoFullName").asString()).isEqualTo(repo);
          assertThat(data.get("version").asString()).isEqualTo(SDK_VERSION);
          assertThat(data.get("failureCode").isNull()).isTrue();
          // Stored with microseconds, so the event's duration may differ by one millisecond.
          assertThat(data.get("durationMs").asLong()).isCloseTo(expectedDuration, within(1L));
        });
  }

  @Test
  void terminalFailure_publishesRunFinishedFailed_withFailureCode() {
    fakes.on(
        LINT_SPEC,
        ctx -> new StepResult.Fail(ErrorCode.LINT_FAILED, "the spec has a lint problem"));

    publish(new GenerationJob(runId, 0));

    awaitTerminal();
    GenerationRun run = reload();
    assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
    assertThat(runFinishedFor(runId))
        .singleElement()
        .satisfies(event -> {
          JsonNode data = event.get("data");
          assertThat(data.get("status").asString()).isEqualTo("FAILED");
          assertThat(data.get("failureCode").asString()).isEqualTo("LINT_FAILED");
          assertThat(data.get("failureCode").asString()).isEqualTo(run.getFailureCode());
        });
  }

  @Test
  void cancel_publishesRunFinishedCancelled() {
    fakes.on(SYNTAX_CHECK, NTF02EventsIT::blockUntilCancelled);

    publish(new GenerationJob(runId, 0));
    await().atMost(Duration.ofSeconds(10)).until(() -> reload().getCurrentStep() == SYNTAX_CHECK);
    rabbit.convertAndSend(Queues.CONTROL_EXCHANGE, "", new ControlMessage("CANCEL", runId));

    await().atMost(Duration.ofSeconds(10)).until(() -> reload().getStatus() == RunStatus.CANCELLED);
    assertThat(runFinishedFor(runId))
        .singleElement()
        .satisfies(event -> {
          JsonNode data = event.get("data");
          assertThat(data.get("status").asString()).isEqualTo("CANCELLED");
          assertThat(data.get("failureCode").isNull()).isTrue();
          assertThat(data.get("durationMs").isNull()).isFalse();
        });
  }

  @Test
  void retryGiveUp_publishesRunFinishedFailed() {
    fakes.on(
        LINT_SPEC,
        ctx -> {
          throw new TransientException(ErrorCode.STORAGE_ERROR, "blip");
        });

    publish(new GenerationJob(runId, 0));

    await().atMost(Duration.ofSeconds(20)).until(() -> reload().getStatus() == RunStatus.FAILED);
    assertThat(reload().getFailureCode()).isEqualTo("STORAGE_ERROR");
    assertThat(runFinishedFor(runId))
        .singleElement()
        .satisfies(event -> {
          JsonNode data = event.get("data");
          assertThat(data.get("status").asString()).isEqualTo("FAILED");
          assertThat(data.get("failureCode").asString()).isEqualTo("STORAGE_ERROR");
        });
  }

  @Test
  void internalFailure_publishesRunFinishedFailed() {
    fakes.on(
        LINT_SPEC,
        ctx -> {
          throw new RuntimeException("secret detail");
        });

    publish(new GenerationJob(runId, 0));

    awaitTerminal();
    assertThat(reload().getFailureCode()).isEqualTo("INTERNAL");
    assertThat(runFinishedFor(runId))
        .singleElement()
        .satisfies(event -> {
          JsonNode data = event.get("data");
          assertThat(data.get("status").asString()).isEqualTo("FAILED");
          assertThat(data.get("failureCode").asString()).isEqualTo("INTERNAL");
        });
  }

  @Test
  void alreadyTerminalRun_secondTerminalWrite_publishesNothing() {
    publish(new GenerationJob(runId, 0));
    awaitTerminal();
    assertThat(reload().getStatus()).isEqualTo(RunStatus.SUCCESS);

    // A redelivered job finds the run terminal and writes nothing, so no second event appears.
    publish(new GenerationJob(runId, 0));

    await()
        .during(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(3))
        .until(() -> runFinishedFor(runId).size() == 1);
    assertThat(runFinishedFor(runId)).hasSize(1);
  }

  @Test
  void durationMs_isNull_whenRunNeverStarted() {
    // A run whose project is missing fails before its first status write, so it never starts.
    jdbc.update("UPDATE projects SET deleted_at = now() WHERE id = ?", projectId);

    publish(new GenerationJob(runId, 0));

    awaitTerminal();
    GenerationRun run = reload();
    assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
    assertThat(run.getStartedAt()).isNull();
    assertThat(runFinishedFor(runId))
        .singleElement()
        .satisfies(event -> {
          assertThat(event.get("data").get("status").asString()).isEqualTo("FAILED");
          assertThat(event.get("data").get("durationMs").isNull()).isTrue();
        });
  }

  @Test
  void previewRun_emitsNoRunFinished() {
    // A preview run ends on every push to its PR, so none of its terminal writes emit an event.
    GenerationRun previewSuccess = newRun(RunTrigger.PR_PREVIEW);
    publish(new GenerationJob(previewSuccess.getId(), 0));
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> reload(previewSuccess.getId()).getStatus() == RunStatus.SUCCESS);
    assertThat(runFinishedFor(previewSuccess.getId())).isEmpty();

    fakes.on(LINT_SPEC, ctx -> new StepResult.Fail(ErrorCode.LINT_FAILED, "lint"));
    GenerationRun previewFailed = newRun(RunTrigger.PR_PREVIEW);
    publish(new GenerationJob(previewFailed.getId(), 0));
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> reload(previewFailed.getId()).getStatus() == RunStatus.FAILED);
    assertThat(runFinishedFor(previewFailed.getId())).isEmpty();

    // The same paths for a MANUAL run still write one event each.
    fakes.reset();
    GenerationRun manualSuccess = newRun(RunTrigger.MANUAL);
    publish(new GenerationJob(manualSuccess.getId(), 0));
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> reload(manualSuccess.getId()).getStatus() == RunStatus.SUCCESS);
    assertThat(runFinishedFor(manualSuccess.getId())).hasSize(1);

    fakes.on(LINT_SPEC, ctx -> new StepResult.Fail(ErrorCode.LINT_FAILED, "lint"));
    GenerationRun manualFailed = newRun(RunTrigger.MANUAL);
    publish(new GenerationJob(manualFailed.getId(), 0));
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> reload(manualFailed.getId()).getStatus() == RunStatus.FAILED);
    assertThat(runFinishedFor(manualFailed.getId())).hasSize(1);
  }

  @Test
  void publishFails_rollsBackRunStatusAndEvent() {
    fakes.failPublishes(true);

    // Called directly, so the failure is not turned into a FAILED run by the job listener.
    assertThatThrownBy(() -> runner.run(runId))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("outbox is unavailable");

    GenerationRun run = reload();
    assertThat(run.getStatus()).isEqualTo(RunStatus.RUNNING);
    assertThat(run.getFinishedAt()).isNull();
    assertThat(runFinishedFor(runId)).isEmpty();
  }

  @Test
  void softDeletedProject_cancelledRun_writesOneRunFinishedCancelled() {
    fakes.on(SYNTAX_CHECK, NTF02EventsIT::blockUntilCancelled);

    publish(new GenerationJob(runId, 0));
    await().atMost(Duration.ofSeconds(10)).until(() -> reload().getCurrentStep() == SYNTAX_CHECK);
    // The project is deleted while its run is in flight. A plain findById would not see it.
    jdbc.update("UPDATE projects SET deleted_at = now() WHERE id = ?", projectId);
    rabbit.convertAndSend(Queues.CONTROL_EXCHANGE, "", new ControlMessage("CANCEL", runId));

    await().atMost(Duration.ofSeconds(10)).until(() -> reload().getStatus() == RunStatus.CANCELLED);
    assertThat(runFinishedFor(runId))
        .singleElement()
        .satisfies(event -> {
          assertThat(event.get("data").get("status").asString()).isEqualTo("CANCELLED");
          assertThat(event.get("data").get("projectId").asString()).isEqualTo(projectId);
        });
  }

  /** Holds the step until the run is cancelled, as the sandbox step does. */
  private static StepResult blockUntilCancelled(RunContext ctx) throws InterruptedException {
    while (true) {
      ctx.checkCancelled();
      Thread.sleep(POLL);
    }
  }

  /** A run of this project with the given trigger, in QUEUED, with its version already set. */
  private GenerationRun newRun(RunTrigger trigger) {
    GenerationRun run = new GenerationRun(null, projectId, configId, trigger, false, EPOCH);
    run.setChangeType(ChangeType.MINOR);
    run.setSdkVersion(SDK_VERSION);
    if (trigger == RunTrigger.PR_PREVIEW) {
      run.setPreviewPrNumber(++previewPr);
    }
    return runs.saveAndFlush(run);
  }

  /** The RunFinished envelopes in the outbox for run {@code id}, parsed from their payloads. */
  private List<JsonNode> runFinishedFor(String id) {
    return outbox.findAll().stream()
        .filter(row -> "RunFinished".equals(row.getType()))
        .map(OutboxEvent::getPayload)
        .map(JSON::readTree)
        .filter(event -> id.equals(event.get("data").get("runId").asString()))
        .toList();
  }

  private void publish(GenerationJob job) {
    rabbit.convertAndSend(Queues.JOBS_EXCHANGE, Queues.JOBS_ROUTING_KEY, job);
  }

  private void awaitTerminal() {
    await().atMost(Duration.ofSeconds(20)).until(() -> reload().getStatus().isTerminal());
  }

  private GenerationRun reload() {
    return reload(runId);
  }

  private GenerationRun reload(String id) {
    return runs.findById(id).orElseThrow();
  }

  /** What a fake step does when it runs. */
  interface Behaviour {
    StepResult run(RunContext ctx) throws Exception;
  }

  /** The fakes the beans share: per-step behaviour and whether the outbox is up. */
  static final class Fakes {

    private final Map<StepName, Behaviour> behaviour = new ConcurrentHashMap<>();
    private final AtomicBoolean publishFails = new AtomicBoolean();

    void reset() {
      behaviour.clear();
      publishFails.set(false);
    }

    void on(StepName step, Behaviour next) {
      behaviour.put(step, next);
    }

    void failPublishes(boolean fails) {
      publishFails.set(fails);
    }

    boolean publishFails() {
      return publishFails.get();
    }

    /** The fake step for {@code name}: its behaviour if set, otherwise a default that continues. */
    PipelineStep step(StepName name) {
      return new PipelineStep() {
        @Override
        public StepName name() {
          return name;
        }

        @Override
        public StepResult execute(RunContext ctx) throws Exception {
          Behaviour next = behaviour.get(name);
          return next != null ? next.run(ctx) : defaultResult(name);
        }
      };
    }

    private static StepResult defaultResult(StepName name) {
      return switch (name) {
        case RUN_GENERATORS ->
            new StepResult.Continue(new RunGeneratorsStep.Output(0, "generation"));
        case CALC_VERSION -> new StepResult.Continue(new CalcVersionStep.Output(SDK_VERSION, true));
        default -> new StepResult.Continue(name.name() + "-out");
      };
    }
  }

  /** A publisher that fails while {@link Fakes#failPublishes} is set, as a broken outbox would. */
  static class FailingPublisher extends DomainEventPublisher {

    private final Fakes fakes;

    FailingPublisher(OutboxEventRepository outbox, Fakes fakes) {
      super(outbox);
      this.fakes = fakes;
    }

    @Override
    public void publish(DomainEvent event) {
      if (fakes.publishFails()) {
        throw new IllegalStateException("outbox is unavailable");
      }
      super.publish(event);
    }
  }

  /**
   * Boots the worker's listener, control and retry beans against the containers. The messaging
   * classes are package-private, so they are scanned by name rather than referenced.
   */
  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  @EntityScan("dev.emitkit.domain")
  @EnableJpaRepositories("dev.emitkit.domain")
  @EnableConfigurationProperties(WorkerProperties.class)
  @ComponentScan(
      basePackages = "dev.emitkit.worker.messaging",
      useDefaultFilters = false,
      includeFilters =
          @ComponentScan.Filter(
              type = FilterType.REGEX,
              pattern =
                  "dev\\.emitkit\\.worker\\.messaging\\.(RabbitTopologyConfig|RunLock"
                      + "|ControlListener|GenerationJobListener|RetryRouter|CancelCleanup)"))
  @Import({CancellationRegistry.class, RunLoggerFactory.class, RunEvents.class})
  static class TestApp {

    @Bean
    Fakes fakes() {
      return new Fakes();
    }

    @Bean
    DomainEventPublisher domainEventPublisher(OutboxEventRepository outbox, Fakes fakes) {
      return new FailingPublisher(outbox, fakes);
    }

    @Bean
    VcsProvider vcsProvider() {
      return mock(VcsProvider.class);
    }

    @Bean
    WorkDir workDir() throws IOException {
      return new WorkDir(Files.createTempDirectory("ntf02-"));
    }

    @Bean
    PipelineRunner pipelineRunner(
        Fakes fakes,
        GenerationRunRepository runs,
        ProjectRepository projects,
        ProjectConfigRepository configs,
        VcsProvider vcsProvider,
        PlatformTransactionManager transactions,
        CancellationRegistry cancellation,
        RunLoggerFactory loggers,
        WorkDir workDir,
        SdkVersionRepository sdkVersions,
        RunEvents runEvents) {
      List<PipelineStep> steps = new ArrayList<>();
      for (StepName name : StepName.values()) {
        steps.add(
            name == StepName.FINALIZE
                ? new FinalizeStep(workDir, runs, sdkVersions, transactions, runEvents)
                : fakes.step(name));
      }
      return new PipelineRunner(
          steps,
          runs,
          projects,
          configs,
          vcsProvider,
          transactions,
          cancellation,
          loggers,
          workDir,
          mock(StepTimings.class),
          runEvents);
    }
  }
}
