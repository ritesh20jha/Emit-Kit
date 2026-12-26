package dev.emitkit.worker.steps;

import static dev.emitkit.domain.StepName.DIFF_SPEC;
import static dev.emitkit.domain.StepName.FETCH_SPEC;
import static dev.emitkit.domain.StepName.PARSE_SPEC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.spec.diff.SpecDiff;
import dev.emitkit.spec.diff.SpecDiffer;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ApiModelJson;
import dev.emitkit.vcs.CommitFile;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.VcsProviderId;
import dev.emitkit.vcs.WebhookVerifier;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import dev.emitkit.vcs.ratelimit.RateLimitPolicy;
import dev.emitkit.worker.pipeline.CancellationRegistry;
import dev.emitkit.worker.pipeline.PipelineRunner;
import dev.emitkit.worker.pipeline.PipelineStep;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.RunLogger;
import dev.emitkit.worker.pipeline.StepOutputs;
import dev.emitkit.worker.pipeline.StepResult;
import dev.emitkit.worker.pipeline.StepTimings;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * FETCH_SPEC, PARSE_SPEC and DIFF_SPEC per spec source, through the real steps against PostgreSQL
 * 18 and an in-memory VCS. The other steps are scripted no-ops, as in WRK03FetchParseTest.
 */
@SpringBootTest(
    classes = SRC04PerSourcePipelineIT.TestApp.class,
    properties = {
      "spring.jpa.hibernate.ddl-auto=validate",
      "spring.flyway.enabled=true",
      "emitkit.vault.cipher=local"
    })
@Testcontainers
class SRC04PerSourcePipelineIT {

  private static final String BRANCH = "main";
  private static final String SPEC_PATH = "openapi.yaml";
  private static final String BILLING_PATH = "specs/billing.yaml";
  private static final String URL_SOURCE = "https://example.com/openapi.yaml";
  private static final Instant T0 = Instant.parse("2026-11-01T10:00:00Z");
  private static final Instant T1 = Instant.parse("2026-11-02T10:00:00Z");
  private static final Instant T2 = Instant.parse("2026-11-03T10:00:00Z");
  private static final Instant T3 = Instant.parse("2026-11-04T10:00:00Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final AtomicLong SEQUENCE = new AtomicLong();

  /** The default source's spec: a Pets API. */
  private static final String PETS =
      """
      openapi: 3.0.3
      info:
        title: Pets
        version: 1.0.0
      paths:
        /pets:
          get:
            operationId: listPets
            responses:
              '200':
                description: ok
      """;

  /** The billing source's spec, first version. */
  private static final String BILLING_V1 =
      """
      openapi: 3.0.3
      info:
        title: Billing
        version: 1.0.0
      paths:
        /invoices:
          get:
            operationId: listInvoices
            responses:
              '200':
                description: ok
      """;

  /** The billing source's spec, second version: one more path. */
  private static final String BILLING_V2 =
      """
      openapi: 3.0.3
      info:
        title: Billing
        version: 1.1.0
      paths:
        /invoices:
          get:
            operationId: listInvoices
            responses:
              '200':
                description: ok
        /refunds:
          get:
            operationId: listRefunds
            responses:
              '200':
                description: ok
      """;

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6-alpine");

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private SpecSourceRepository specSources;
  @Autowired private GenerationRunRepository runs;
  @Autowired private SpecSnapshotRepository snapshots;
  @Autowired private PlatformTransactionManager transactions;

  @TempDir Path workRoot;

  private final InMemoryVcsClient vcs = new InMemoryVcsClient();
  private Project project;
  private ProjectConfig config;
  private String repo;
  private SpecSource defaultSource;
  private SpecSource billing;

  @BeforeEach
  void seedProjectAndRepo() {
    long n = SEQUENCE.incrementAndGet();
    User creator =
        users.saveAndFlush(
            new User(null, n, "user" + n, "User " + n, "user" + n + "@example.com", "https://a"));
    Organization org =
        orgs.saveAndFlush(
            new Organization(null, "github", "org-" + n, "org" + n, "Org " + n, false, null));
    repo = "acme/api-" + n;
    vcs.createRepo("acme", "api-" + n, false);
    project =
        projects.saveAndFlush(
            new Project(
                null, org.getId(), repo, SPEC_PATH, BRANCH, OutputMode.APPEND, creator.getId()));
    config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, creator.getId()));
    // The default source is created with the project, by the database.
    defaultSource = specSources.findDefault(project.getId()).orElseThrow();
    billing = repoFileSource("billing", BILLING_PATH);
  }

  @Test
  void fetchSpec_readsSourcesOwnPath() {
    commit(SPEC_PATH, PETS);
    String head = commit(BILLING_PATH, BILLING_V1);
    GenerationRun run = queueRun(billing, T1);

    StepResult fetched =
        new FetchSpecStep(runs, transactions)
            .execute(context(reload(run.getId()), billing, () -> vcs));

    // FETCH_SPEC records the branch head commit, not the blob sha of the file.
    assertThat(fetched).isEqualTo(new StepResult.Continue(new FetchOutput(head, BILLING_V1)));
    assertThat(reload(run.getId()).getCommitSha()).isEqualTo(head);

    runner().run(run.getId());

    GenerationRun done = reload(run.getId());
    assertThat(done.getSpecSourceId()).isEqualTo(billing.getId());
    assertThat(snapshots.findById(done.getSpecSnapshotId()).orElseThrow().getRawContent())
        .isEqualTo(BILLING_V1);
  }

  @Test
  void parseSpec_sameContentInTwoSources_storesTwoSnapshots() {
    commit(SPEC_PATH, PETS);
    commit(BILLING_PATH, PETS);
    GenerationRun defaultRun = queueRun(defaultSource, T0);
    runner().run(defaultRun.getId());
    GenerationRun billingRun = queueRun(billing, T1);

    runner().run(billingRun.getId());

    String defaultSnapshot = reload(defaultRun.getId()).getSpecSnapshotId();
    String billingSnapshot = reload(billingRun.getId()).getSpecSnapshotId();
    assertThat(billingSnapshot).isNotEqualTo(defaultSnapshot);
    assertThat(snapshots.findById(defaultSnapshot).orElseThrow().getSpecSourceId())
        .isEqualTo(defaultSource.getId());
    assertThat(snapshots.findById(billingSnapshot).orElseThrow().getSpecSourceId())
        .isEqualTo(billing.getId());
    assertThat(snapshots.findByProjectIdOrderByCreatedAtDesc(project.getId())).hasSize(2);

    // Another billing run of the same content reuses billing's snapshot.
    GenerationRun again = queueRun(billing, T2);
    runner().run(again.getId());

    assertThat(reload(again.getId()).getSpecSnapshotId()).isEqualTo(billingSnapshot);
    assertThat(snapshots.findByProjectIdOrderByCreatedAtDesc(project.getId())).hasSize(2);
  }

  @Test
  void diffSpec_comparesAgainstSameSourcesLastRun() {
    commit(SPEC_PATH, PETS);
    commit(BILLING_PATH, BILLING_V1);
    GenerationRun defaultFirst = queueRun(defaultSource, T0);
    runner().run(defaultFirst.getId());
    markSucceeded(defaultFirst.getId());

    // The default source has a successful run, but billing has none: this is billing's first run.
    GenerationRun billingFirst = queueRun(billing, T1);
    runner().run(billingFirst.getId());
    assertThat(output(billingFirst.getId(), DIFF_SPEC, DiffSpecStep.Output.class))
        .hasValue(new DiffSpecStep.Output(true));
    markSucceeded(billingFirst.getId());

    // Default's newer successful run must not be the baseline of billing's next run.
    GenerationRun defaultSecond = queueRun(defaultSource, T2);
    runner().run(defaultSecond.getId());
    markSucceeded(defaultSecond.getId());

    commit(BILLING_PATH, BILLING_V2);
    GenerationRun billingSecond = queueRun(billing, T3);
    runner().run(billingSecond.getId());

    assertThat(output(billingSecond.getId(), DIFF_SPEC, DiffSpecStep.Output.class))
        .hasValue(new DiffSpecStep.Output(false));
    ApiModel before = model(billingFirst.getId());
    ApiModel after = model(billingSecond.getId());
    SpecDiff expected = new SpecDiffer().diff(before, after);
    // The column is JSON, so PostgreSQL reformats the text. Compare the parsed documents.
    assertThat(JSON.readTree(reload(billingSecond.getId()).getDiffSummary()))
        .isEqualTo(JSON.readTree(JSON.writeValueAsString(expected)));
  }

  @Test
  void urlSource_failsWithNotImplemented_untilSrc07() {
    SpecSource remote =
        specSources.saveAndFlush(
            new SpecSource(
                null, project.getId(), "remote", "remote", SpecSourceKind.URL, null, URL_SOURCE));
    GenerationRun run = queueRun(remote, T1);
    // The repository name is invalid, so the URL check must come before the name check.
    Project badRepo =
        new Project(
            null,
            project.getOrgId(),
            "not a repo",
            SPEC_PATH,
            BRANCH,
            OutputMode.APPEND,
            project.getCreatedBy());

    // The supplier throws, so any VCS use fails the test.
    StepResult result =
        new FetchSpecStep(runs, transactions)
            .execute(
                new RunContext(
                    reload(run.getId()),
                    badRepo,
                    config,
                    () -> {
                      throw new AssertionError("a URL source must not reach the VCS");
                    },
                    RunLogger.NOOP,
                    new CancellationRegistry(runs),
                    remote));

    assertThat(result)
        .isEqualTo(
            new StepResult.Fail(
                ErrorCode.NOT_IMPLEMENTED, "URL spec sources are fetched once SRC-07 lands"));
    assertThat(reload(run.getId()).getCommitSha()).isNull();
  }

  /** A saved REPO_FILE source of the project, reading {@code specPath}. */
  private SpecSource repoFileSource(String slug, String specPath) {
    return specSources.saveAndFlush(
        new SpecSource(
            null, project.getId(), slug, slug, SpecSourceKind.REPO_FILE, specPath, null));
  }

  /** A queued run of the project on {@code source}, created at {@code createdAt}. */
  private GenerationRun queueRun(SpecSource source, Instant createdAt) {
    GenerationRun run =
        new GenerationRun(
            null, project.getId(), config.getId(), RunTrigger.MANUAL, false, createdAt);
    run.setSpecSourceId(source.getId());
    return runs.saveAndFlush(run);
  }

  /** Marks a run SUCCESS, so the next diff of its source can compare against it. */
  private void markSucceeded(String runId) {
    GenerationRun run = reload(runId);
    run.setStatus(RunStatus.SUCCESS);
    runs.saveAndFlush(run);
  }

  /** Commits one file on the default branch of the test repo and returns the new head sha. */
  private String commit(String path, String content) {
    return vcs.commitTree(repo, BRANCH, List.of(new CommitFile(path, content)), "test").sha();
  }

  private RunContext context(
      GenerationRun run, SpecSource source, Supplier<VcsClient> vcsSupplier) {
    return new RunContext(
        run, project, config, vcsSupplier, RunLogger.NOOP, new CancellationRegistry(runs), source);
  }

  /** A runner with the three real steps and scripted no-op steps for the other ten. */
  private PipelineRunner runner() {
    List<PipelineStep> steps = new ArrayList<>();
    steps.add(new FetchSpecStep(runs, transactions));
    steps.add(new ParseSpecStep(runs, snapshots, transactions));
    steps.add(new DiffSpecStep(runs, snapshots, transactions));
    for (StepName name : StepName.values()) {
      if (name != FETCH_SPEC && name != PARSE_SPEC && name != DIFF_SPEC) {
        steps.add(noOp(name));
      }
    }
    return new PipelineRunner(
        steps,
        runs,
        projects,
        configs,
        specSources,
        provider(),
        transactions,
        new CancellationRegistry(runs),
        runId -> RunLogger.NOOP,
        InstantSource.system(),
        new WorkDir(workRoot),
        mock(StepTimings.class),
        new RunEvents(mock(DomainEventPublisher.class), projects));
  }

  private static PipelineStep noOp(StepName name) {
    return new PipelineStep() {
      @Override
      public StepName name() {
        return name;
      }

      @Override
      public StepResult execute(RunContext ctx) {
        return new StepResult.Continue(name.name() + "-out");
      }
    };
  }

  /** Hands the test's in-memory VCS to the runner, whatever the creator. */
  private VcsProvider provider() {
    return new VcsProvider() {
      @Override
      public VcsProviderId id() {
        return VcsProviderId.GITHUB;
      }

      @Override
      public VcsClient forUser(String accessToken) {
        throw new UnsupportedOperationException("forUser");
      }

      @Override
      public VcsClient forProject(String creatorUserId) {
        return vcs;
      }

      @Override
      public VcsClient forUser(String accessToken, String userId, RateLimitPolicy policy) {
        throw new UnsupportedOperationException("forUser");
      }

      @Override
      public VcsClient forProject(String creatorUserId, RateLimitPolicy policy) {
        throw new UnsupportedOperationException("forProject with policy");
      }

      @Override
      public WebhookVerifier webhookVerifier() {
        throw new UnsupportedOperationException("webhookVerifier");
      }
    };
  }

  /** The API model of the snapshot a run points at. */
  private ApiModel model(String runId) {
    String snapshotId = reload(runId).getSpecSnapshotId();
    return ApiModelJson.fromJson(snapshots.findById(snapshotId).orElseThrow().getApiModel());
  }

  private <T> Optional<T> output(String runId, StepName step, Class<T> type) {
    return StepOutputs.read(reload(runId).getStepOutputs(), step, type);
  }

  private GenerationRun reload(String runId) {
    return runs.findById(runId).orElseThrow();
  }

  /** Boots JPA and Flyway against the container, with the domain's entities and repositories. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  @EntityScan("dev.emitkit.domain")
  @EnableJpaRepositories("dev.emitkit.domain")
  static class TestApp {}
}
