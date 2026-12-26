package dev.emitkit.api.events;

import static dev.emitkit.domain.RunStatus.AWAITING_APPROVAL;
import static dev.emitkit.domain.RunStatus.QUEUED;
import static dev.emitkit.domain.RunStatus.RUNNING;
import static dev.emitkit.domain.RunStatus.SUCCESS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.projects.ProjectService;
import dev.emitkit.api.runs.RunService;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.messaging.GenerationJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.Decision;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OAuthAccountRepository;
import dev.emitkit.domain.OrgMemberRepository;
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
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * NTF-02: the API's terminal status writes emit one RunFinished each, in the transaction that saves
 * the status. Each test drives one path through the services and reads the outbox rows it wrote.
 */
@SpringBootTest(
    properties = {
      "emitkit.outbox.relay.enabled=false",
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})
class NTF02ApiRunEventsIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant BASE = Instant.parse("2026-11-01T10:00:00Z");

  @Autowired private RunService runService;
  @Autowired private ProjectService projectService;
  @MockitoSpyBean private RabbitTemplate rabbit;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private OAuthAccountRepository oauth;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private SpecSourceRepository specSources;
  @Autowired private GenerationRunRepository runs;
  @Autowired private RunApprovalRepository approvals;
  @Autowired private OutboxEventRepository outbox;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private JdbcClient jdbc;

  private User creator;
  private Project project;
  private ProjectConfig config;

  @BeforeEach
  void seed() {
    // Outbox rows reference the organization, so they go before it; runs go before their project.
    outbox.deleteAll();
    approvals.deleteAll();
    runs.deleteAllInBatch();
    configs.deleteAll();
    // Raw SQL, so soft-deleted rows go too; the entity hides them from its own queries.
    jdbc.sql("delete from projects").update();
    orgMembers.deleteAll();
    organizations.deleteAll();
    oauth.deleteAll();
    users.deleteAll();

    creator = users.save(new User(null, 1, "owner", null, null, "https://avatars.example.com/u/1"));
    Organization org =
        organizations.save(new Organization(null, null, "vcs-acme", "acme", "acme", false, null));
    project =
        projects.save(
            new Project(
                null,
                org.getId(),
                "acme/widgets",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                creator.getId()));
    config =
        configs.save(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, creator.getId()));
  }

  @Test
  void jobPublishFailure_publishesRunFinishedFailed() {
    doThrow(new AmqpConnectException(new IOException("broker down")))
        .when(rabbit)
        .convertAndSend(
            eq(Queues.JOBS_EXCHANGE), eq(Queues.JOBS_ROUTING_KEY), any(GenerationJob.class));
    SpecSource source = specSources.findDefault(project.getId()).orElseThrow();

    // The job cannot be queued after the commit, so the API marks the run FAILED and rethrows.
    assertThatThrownBy(
            () -> runService.create(source, RunTrigger.MANUAL, false, creator.getId(), null))
        .isInstanceOf(AppException.class);

    String runId = runs.findAll().getFirst().getId();
    assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(RunStatus.FAILED);
    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("FAILED");
    assertThat(data.get("failureCode").asString()).isEqualTo("INTERNAL");
    assertThat(data.get("trigger").asString()).isEqualTo("MANUAL");
  }

  @Test
  void jobPublishFailure_afterCancel_keepsCancelledAndPublishesOneRunFinished() {
    // The send hangs until the user cancels the queued run, then fails. The cancel commits in its
    // own transaction, so the run is already CANCELLED when the failure marks it.
    doAnswer(
            invocation -> {
              String queued = runs.findAll().getFirst().getId();
              TransactionTemplate newTransaction = new TransactionTemplate(transactions);
              newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
              newTransaction.executeWithoutResult(status -> runService.cancel(queued));
              throw new AmqpConnectException(new IOException("broker down"));
            })
        .when(rabbit)
        .convertAndSend(
            eq(Queues.JOBS_EXCHANGE), eq(Queues.JOBS_ROUTING_KEY), any(GenerationJob.class));
    SpecSource source = specSources.findDefault(project.getId()).orElseThrow();

    assertThatThrownBy(
            () -> runService.create(source, RunTrigger.MANUAL, false, creator.getId(), null))
        .isInstanceOf(AppException.class);

    String runId = runs.findAll().getFirst().getId();
    assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(RunStatus.CANCELLED);
    assertThat(finishedData(runId).get("status").asString()).isEqualTo("CANCELLED");
  }

  @Test
  void cancelQueuedRun_publishesRunFinishedCancelled() {
    String runId = seedRun(QUEUED).getId();

    runService.cancel(runId);

    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("CANCELLED");
    assertThat(data.get("failureCode").isNull()).isTrue();
    assertThat(data.get("projectId").asString()).isEqualTo(project.getId());
    assertThat(data.get("specSourceId").asString())
        .isEqualTo(specSources.findDefault(project.getId()).orElseThrow().getId());
  }

  @Test
  void rejectApproval_publishesRunFinishedCancelled() {
    String runId = seedRun(AWAITING_APPROVAL).getId();
    approvals.saveAndFlush(new RunApproval(null, runId, BASE));

    runService.decideApproval(runId, creator.getId(), Decision.REJECTED, "breaks clients");

    JsonNode data = finishedData(runId);
    assertThat(data.get("status").asString()).isEqualTo("CANCELLED");
    assertThat(data.get("failureCode").asString()).isEqualTo("BREAKING_BLOCKED");
  }

  @Test
  void deleteProject_cancelsInFlight_publishesOnePerRun() {
    String queued = seedRun(QUEUED).getId();
    String awaiting = seedRun(AWAITING_APPROVAL).getId();
    String queuedAgain = seedRun(QUEUED).getId();
    String running = seedRun(RUNNING).getId();
    String success = seedRun(SUCCESS).getId();

    projectService.softDelete(project);

    // The running run stays RUNNING for its worker to stop, so it publishes nothing yet.
    for (String cancelled : List.of(queued, awaiting, queuedAgain)) {
      assertThat(finishedData(cancelled).get("status").asString()).isEqualTo("CANCELLED");
    }
    assertThat(finishedEvents(running)).isEmpty();
    assertThat(finishedEvents(success)).isEmpty();
    assertThat(runs.findById(running).orElseThrow().getStatus()).isEqualTo(RUNNING);
    assertThat(runs.findById(running).orElseThrow().isCancelRequested()).isTrue();
    assertThat(outbox.findAll().stream().filter(row -> "RunFinished".equals(row.getType())))
        .hasSize(3);
  }

  private GenerationRun seedRun(RunStatus status) {
    GenerationRun run =
        new GenerationRun(null, project.getId(), config.getId(), RunTrigger.MANUAL, false, BASE);
    run.setStatus(status);
    return runs.saveAndFlush(run);
  }

  /** The RunFinished envelopes in the outbox for run {@code runId}, parsed from their payloads. */
  private List<JsonNode> finishedEvents(String runId) {
    return outbox.findAll().stream()
        .filter(row -> "RunFinished".equals(row.getType()))
        .map(OutboxEvent::getPayload)
        .map(JSON::readTree)
        .filter(event -> runId.equals(event.get("data").get("runId").asString()))
        .toList();
  }

  /** The data of the one RunFinished event for run {@code runId}. */
  private JsonNode finishedData(String runId) {
    List<JsonNode> events = finishedEvents(runId);
    assertThat(events).hasSize(1);
    return events.getFirst().get("data");
  }
}
