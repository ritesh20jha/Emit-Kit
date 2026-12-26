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
import dev.emitkit.domain.BreakingGate;
import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.Decision;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.LintResultRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutboxEvent;
import dev.emitkit.domain.OutboxEventRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunApproval;
import dev.emitkit.domain.RunApprovalRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.spec.diff.Change;
import dev.emitkit.spec.diff.ChangeKind;
import dev.emitkit.spec.diff.OpChange;
import dev.emitkit.spec.diff.OpRef;
import dev.emitkit.spec.diff.SpecDiff;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import dev.emitkit.worker.logs.RunLoggerFactory;
import dev.emitkit.worker.messaging.MessagingTestBeans;
import dev.emitkit.worker.pipeline.CancellationRegistry;
import dev.emitkit.worker.pipeline.PipelineRunner;
import dev.emitkit.worker.pipeline.PipelineStep;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.RunLogger;
import dev.emitkit.worker.pipeline.StepResult;
import dev.emitkit.worker.pipeline.StepTimings;
import dev.emitkit.worker.steps.BreakingGateStep;
import dev.emitkit.worker.steps.CalcVersionStep;
import dev.emitkit.worker.steps.CommitOutputStep;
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
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
 * The worker's RunFinished events (NTF-02), read from the outbox after each terminal write. The
 * job, control and retry listeners run against RabbitMQ, with PostgreSQL and Redis behind them. The
 * pipeline steps are fakes, except FINALIZE, which is the real step.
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

  /** Two breaking changes: a removed operation and a removed parameter. */
  private static final SpecDiff BREAKING_DIFF =
      new SpecDiff(
          List.of(),
          List.of(new OpRef("deletePet", "DELETE", "/pets/{id}")),
          List.of(
              new OpChange(
                  new OpRef("listPets", "GET", "/pets"),
                  List.of(new Change(ChangeKind.PARAM_REMOVED, "query.limit", true)))));

  private static final int BREAKING_CHANGES = 2;
  private static final Duration WAIT = Duration.ofSeconds(20);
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
  @Autowired private SpecSourceRepository specSources;
  @Autowired private GenerationRunRepository runs;
  @Autowired private OutboxEventRepository outbox;
  @Autowired private RabbitTemplate rabbit;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PipelineRunner runner;
  @Autowired private Fakes fakes;
  @Autowired private RunApprovalRepository approvals;
  @Autowired private LintResultRepository lintResults;
  @Autowired private CancellationRegistry cancellation;
  @Autowired private BreakingGateStep breakingGate;
  @Autowired private CommitOutputStep commitOutput;
  @Autowired private WorkDir workDir;

  private String orgId;
  private String projectId;
  private String configId;
  private String creatorId;
  private String repo;
  private String runId;
  private InMemoryVcsClient vcs;

  @BeforeEach
  void seed() {
    long n = SEQUENCE.incrementAndGet();
    fakes.reset();
    outbox.deleteAll();
    User creator =
        users.saveAndFlush(
            new User(null, n, "user" + n, "User " + n, "user" + n + "@example.com", "https://a"));
    creatorId = creator.getId();
    Organization org =
        orgs.saveAndFlush(
            new Organization(null, "github", "org-" + n, "org" + n, "Org " + n, false, null));
    repo = "acme/PetStore-" + n;
    vcs = new InMemoryVcsClient();
    vcs.createRepo("acme", "PetStore-" + n, false);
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
  void finalizeSuccess_publishesRunFinishedSuccess() {
    runAndAwait(runId, RunStatus.SUCCESS);

    JsonNode event = finishedEvent(runId);
    JsonNode data = event.get("data");
    assertThat(event.get("orgId").asString()).isEqualTo(orgId);
    assertThat(data.get("status").asString()).isEqualTo("SUCCESS");
    assertThat(data.get("trigger").asString()).isEqualTo("MANUAL");
    assertThat(data.get("projectId").asString()).isEqualTo(projectId);
    assertThat(data.get("repoFullName").asString()).isEqualTo(repo);
    assertThat(data.get("specSourceId").asString())
        .isEqualTo(specSources.findDefault(projectId).orElseThrow().getId());
    assertThat(data.get("version").asString()).isEqualTo(SDK_VERSION);
    assertThat(data.get("failureCode").isNull()).isTrue();
    GenerationRun run = reload(runId);
    long expected = Duration.between(run.getStartedAt(), run.getFinishedAt()).toMillis();
    // Stored with microseconds, so the duration may differ by one millisecond.
    assertThat(data.get("durationMs").asLong()).isCloseTo(expected, within(1L));
  }

  @Test
  void terminalFailure_publishesRunFinishedFailed_withFailureCode() {
    failLint();

    runAndAwait(runId, RunStatus.FAILED);

    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("FAILED");
    assertThat(data.get("failureCode").asString()).isEqualTo("LINT_FAILED");
  }

  @Test
  void cancel_publishesRunFinishedCancelled() {
    fakes.on(SYNTAX_CHECK, NTF02EventsIT::blockUntilCancelled);
    publish(runId);
    await().atMost(WAIT).until(() -> reload(runId).getCurrentStep() == SYNTAX_CHECK);

    cancel(runId);

    awaitStatus(runId, RunStatus.CANCELLED);
    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("CANCELLED");
    assertThat(data.get("failureCode").isNull()).isTrue();
    assertThat(data.get("durationMs").isNull()).isFalse();
  }

  @Test
  void retryGiveUp_publishesRunFinishedFailed() {
    fakes.on(
        LINT_SPEC,
        ctx -> {
          throw new TransientException(ErrorCode.STORAGE_ERROR, "blip");
        });

    runAndAwait(runId, RunStatus.FAILED);

    assertThat(reload(runId).getFailureCode()).isEqualTo("STORAGE_ERROR");
    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("FAILED");
    assertThat(data.get("failureCode").asString()).isEqualTo("STORAGE_ERROR");
  }

  @Test
  void internalFailure_publishesRunFinishedFailed() {
    fakes.on(
        LINT_SPEC,
        ctx -> {
          throw new RuntimeException("secret detail");
        });

    runAndAwait(runId, RunStatus.FAILED);

    assertThat(reload(runId).getFailureCode()).isEqualTo("INTERNAL");
    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("FAILED");
    assertThat(data.get("failureCode").asString()).isEqualTo("INTERNAL");
  }

  @Test
  void terminalRun_redelivered_publishesNothing() {
    runAndAwait(runId, RunStatus.SUCCESS);

    // The redelivered job finds the run terminal, so the runner returns before any write.
    publish(runId);

    await()
        .during(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(3))
        .until(() -> runFinishedFor(runId).size() == 1);
    assertThat(runFinishedFor(runId)).hasSize(1);
  }

  @Test
  void durationMs_isNull_whenRunNeverStarted() {
    // The project is soft-deleted, so the run fails before its first status write and never starts.
    jdbc.update("UPDATE projects SET deleted_at = now() WHERE id = ?", projectId);

    runAndAwait(runId, RunStatus.FAILED);

    assertThat(reload(runId).getStartedAt()).isNull();
    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("FAILED");
    assertThat(data.get("durationMs").isNull()).isTrue();
  }

  @Test
  void previewRun_emitsNoRunFinished() {
    // A preview run ends on every push to its PR, so none of its terminal writes emit an event.
    String previewOk = newRun(RunTrigger.PR_PREVIEW).getId();
    runAndAwait(previewOk, RunStatus.SUCCESS);
    assertThat(runFinishedFor(previewOk)).isEmpty();

    failLint();
    String previewFailed = newRun(RunTrigger.PR_PREVIEW).getId();
    runAndAwait(previewFailed, RunStatus.FAILED);
    assertThat(runFinishedFor(previewFailed)).isEmpty();

    // The same two paths for a MANUAL run each write one event.
    fakes.reset();
    String manualOk = newRun(RunTrigger.MANUAL).getId();
    runAndAwait(manualOk, RunStatus.SUCCESS);
    assertThat(runFinishedFor(manualOk)).hasSize(1);

    failLint();
    String manualFailed = newRun(RunTrigger.MANUAL).getId();
    runAndAwait(manualFailed, RunStatus.FAILED);
    assertThat(runFinishedFor(manualFailed)).hasSize(1);
  }

  @Test
  void publishFails_rollsBackRunStatusAndEvent() {
    fakes.failPublishes(true);

    // Called directly, so the failure is not turned into a FAILED run by the job listener.
    assertThatThrownBy(() -> runner.run(runId))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("outbox is unavailable");

    GenerationRun run = reload(runId);
    assertThat(run.getStatus()).isEqualTo(RunStatus.RUNNING);
    assertThat(run.getFinishedAt()).isNull();
    assertThat(runFinishedFor(runId)).isEmpty();
  }

  @Test
  void softDeletedProject_cancelledRun_writesOneRunFinishedCancelled() {
    fakes.on(SYNTAX_CHECK, NTF02EventsIT::blockUntilCancelled);
    publish(runId);
    await().atMost(WAIT).until(() -> reload(runId).getCurrentStep() == SYNTAX_CHECK);

    // The project is deleted while its run is in flight. A plain findById would not see it.
    jdbc.update("UPDATE projects SET deleted_at = now() WHERE id = ?", projectId);
    cancel(runId);

    awaitStatus(runId, RunStatus.CANCELLED);
    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("CANCELLED");
    assertThat(data.get("projectId").asString()).isEqualTo(projectId);
  }

  @Test
  void breakingGatePause_publishesApprovalRequestedOnce() {
    setBreakingGate(BreakingGate.REQUIRE_APPROVAL);
    givenBreakingDiff();

    assertThat(breakingGate.execute(contextFor(runId))).isEqualTo(new StepResult.Park());
    JsonNode data = singleEvent("ApprovalRequested", runId).get("data");
    assertThat(data.get("breakingChangeCount").asInt()).isEqualTo(BREAKING_CHANGES);

    // The reviewer approves and the run resumes. The approval exists, so no second event.
    approve();
    assertThat(breakingGate.execute(contextFor(runId)))
        .isEqualTo(new StepResult.Continue(new BreakingGateStep.Output(BREAKING_CHANGES)));
    singleEvent("ApprovalRequested", runId);
  }

  @Test
  void commitOutput_createdPr_publishesPrOpened() {
    givenGeneratedFiles();

    CommitOutputStep.Output output =
        (CommitOutputStep.Output)
            ((StepResult.Continue) commitOutput.execute(contextFor(runId))).output();

    JsonNode data = singleEvent("PrOpened", runId).get("data");
    assertThat(data.get("prNumber").asInt()).isEqualTo(output.prNumber());
    assertThat(data.get("prUrl").asString()).isEqualTo(output.prUrl());
  }

  @Test
  void commitOutput_redeliveredJobWithPrAlreadySaved_publishesNothing() {
    givenGeneratedFiles();
    commitOutput.execute(contextFor(runId));
    singleEvent("PrOpened", runId);

    // The redelivered job loads the run with its PR saved, and openPr returns that same PR.
    commitOutput.execute(contextFor(runId));

    assertThat(eventsFor("PrOpened", runId)).hasSize(1);
    assertThat(vcs.prs()).hasSize(1);
  }

  /**
   * The context a step gets from the runner: the run as stored now, with its project and config.
   */
  private RunContext contextFor(String id) {
    return new RunContext(
        reload(id),
        projects.findById(projectId).orElseThrow(),
        configs.findById(configId).orElseThrow(),
        () -> vcs,
        RunLogger.NOOP,
        cancellation,
        specSources.findDefault(projectId).orElseThrow());
  }

  private void setBreakingGate(BreakingGate policy) {
    ProjectConfig config = configs.findById(configId).orElseThrow();
    config.setBreakingGate(policy);
    configs.saveAndFlush(config);
  }

  /** Stores a diff with two breaking changes on the run, as DIFF_SPEC leaves it. */
  private void givenBreakingDiff() {
    GenerationRun run = reload(runId);
    run.setDiffSummary(JSON.writeValueAsString(BREAKING_DIFF));
    runs.saveAndFlush(run);
  }

  /** Stores one generated file for the run, as PACKAGE_ARTIFACT's input does. */
  private void givenGeneratedFiles() {
    workDir.write(
        runId, "gen-1", List.of(new GeneratedFile("sdk/index.ts", "index", FileKind.GENERATED)));
  }

  private void approve() {
    RunApproval approval = approvals.findByRunId(runId).orElseThrow();
    approval.decide(creatorId, Decision.APPROVED, null, EPOCH);
    approvals.saveAndFlush(approval);
  }

  /** Holds the step until the run is cancelled, as the sandbox step does. */
  private static StepResult blockUntilCancelled(RunContext ctx) throws InterruptedException {
    while (true) {
      ctx.checkCancelled();
      Thread.sleep(POLL);
    }
  }

  private void failLint() {
    fakes.on(LINT_SPEC, ctx -> new StepResult.Fail(ErrorCode.LINT_FAILED, "lint"));
  }

  /** A run of this project with the given trigger, queued, with its version already set. */
  private GenerationRun newRun(RunTrigger trigger) {
    GenerationRun run = new GenerationRun(null, projectId, configId, trigger, false, EPOCH);
    run.setChangeType(ChangeType.MINOR);
    run.setSdkVersion(SDK_VERSION);
    if (trigger == RunTrigger.PR_PREVIEW) {
      // No run is deleted in this class, so one more than the count is unique.
      run.setPreviewPrNumber((int) runs.count() + 1);
    }
    return runs.saveAndFlush(run);
  }

  private void runAndAwait(String id, RunStatus status) {
    publish(id);
    awaitStatus(id, status);
  }

  private void awaitStatus(String id, RunStatus status) {
    await().atMost(WAIT).until(() -> reload(id).getStatus() == status);
  }

  private void publish(String id) {
    rabbit.convertAndSend(Queues.JOBS_EXCHANGE, Queues.JOBS_ROUTING_KEY, new GenerationJob(id, 0));
  }

  private void cancel(String id) {
    rabbit.convertAndSend(Queues.CONTROL_EXCHANGE, "", new ControlMessage("CANCEL", id));
  }

  private GenerationRun reload(String id) {
    return runs.findById(id).orElseThrow();
  }

  /**
   * The envelopes of type {@code type} in the outbox for run {@code id}, parsed from their
   * payloads.
   */
  private List<JsonNode> eventsFor(String type, String id) {
    return outbox.findAll().stream()
        .filter(row -> type.equals(row.getType()))
        .map(OutboxEvent::getPayload)
        .map(JSON::readTree)
        .filter(event -> id.equals(event.get("data").get("runId").asString()))
        .toList();
  }

  private List<JsonNode> runFinishedFor(String id) {
    return eventsFor("RunFinished", id);
  }

  /** The one envelope of type {@code type} for run {@code id}. */
  private JsonNode singleEvent(String type, String id) {
    List<JsonNode> events = eventsFor(type, id);
    assertThat(events).hasSize(1);
    return events.get(0);
  }

  /** The one RunFinished envelope for run {@code id}. */
  private JsonNode finishedEvent(String id) {
    return singleEvent("RunFinished", id);
  }

  private JsonNode finishedData(String id) {
    return finishedEvent(id).get("data");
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
      if (fakes.publishFails.get()) {
        throw new IllegalStateException("outbox is unavailable");
      }
      super.publish(event);
    }
  }

  /** Boots the real listener, control and retry beans through {@link MessagingTestBeans}. */
  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  @EntityScan("dev.emitkit.domain")
  @EnableJpaRepositories("dev.emitkit.domain")
  @Import({
    MessagingTestBeans.class,
    CancellationRegistry.class,
    RunLoggerFactory.class,
    RunEvents.class
  })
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

    /** The real steps the new tests call directly. They are not in the runner's step list. */
    @Bean
    BreakingGateStep breakingGateStep(
        GenerationRunRepository runs,
        RunApprovalRepository approvals,
        PlatformTransactionManager transactions,
        RunEvents runEvents) {
      return new BreakingGateStep(runs, approvals, transactions, runEvents);
    }

    @Bean
    CommitOutputStep commitOutputStep(
        WorkDir workDir,
        GenerationRunRepository runs,
        LintResultRepository lintResults,
        PlatformTransactionManager transactions,
        RunEvents runEvents) {
      return new CommitOutputStep(
          workDir, runs, lintResults, transactions, "http://web.test", runEvents);
    }

    @Bean
    PipelineRunner pipelineRunner(
        Fakes fakes,
        GenerationRunRepository runs,
        ProjectRepository projects,
        ProjectConfigRepository configs,
        SpecSourceRepository specSources,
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
          specSources,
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
