package dev.emitkit.worker.steps;

import static dev.emitkit.domain.StepName.CALC_VERSION;
import static dev.emitkit.domain.StepName.DIFF_SPEC;
import static dev.emitkit.domain.StepName.FETCH_SPEC;
import static dev.emitkit.domain.StepName.PARSE_SPEC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.emitkit.ai.AiProperties;
import dev.emitkit.ai.ChatModelFactory;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.LintResultRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputKind;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.GeneratorOptions;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.Stream;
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
 * The steps of a run on one spec source, through the real steps against PostgreSQL 18 and an
 * in-memory VCS. Covers FETCH_SPEC, PARSE_SPEC and DIFF_SPEC, CALC_VERSION and FINALIZE (versions
 * and release tags per source), RUN_GENERATORS (output under the source's directory, package names
 * with the source's suffix, and the default source's output unchanged from v1). The other steps are
 * scripted no-ops, as in WRK03FetchParseTest.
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
  @Autowired private SdkVersionRepository sdkVersions;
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
        new FetchSpecStep(runs, transactions, mock(FeatureFlags.class))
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
  void calcVersion_usesLastReleaseOfSameSourceOnly() throws Exception {
    commit(SPEC_PATH, PETS);
    commit(BILLING_PATH, BILLING_V1);
    recordRelease(defaultSource, "1.4.0");

    // Billing has no release of its own: its first release is 0.1.0, not a bump of default's 1.4.0.
    GenerationRun billingRun = queueRun(billing, T1);
    assertThat(calcVersion(billingRun, billing))
        .isEqualTo(new StepResult.Continue(new CalcVersionStep.Output("0.1.0", true)));
    assertThat(reload(billingRun.getId()).getSdkVersion()).isEqualTo("0.1.0");
    assertThat(reload(billingRun.getId()).getChangeType()).isEqualTo(ChangeType.MINOR);

    // Default still continues from its own 1.4.0: PETS adds an operation, a minor bump.
    GenerationRun defaultRun = queueRun(defaultSource, T2);
    assertThat(calcVersion(defaultRun, defaultSource))
        .isEqualTo(new StepResult.Continue(new CalcVersionStep.Output("1.5.0", true)));
  }

  @Test
  void calcVersion_highestTagOfSourcePrefixOnly() throws Exception {
    commit(SPEC_PATH, PETS);
    String head = commit(BILLING_PATH, BILLING_V1);
    vcs.createTag(repo, "sdk/v2.0.0", head);
    vcs.createTag(repo, "billing/sdk/v3.1.0", head);
    // Higher than billing's sdk tag: billing reads its mcp tags too, and default never does.
    vcs.createTag(repo, "billing/mcp/v4.0.0", head);

    // No release is recorded for either source, so each continues from its own highest tag.
    GenerationRun defaultRun = queueRun(defaultSource, T1);
    assertThat(calcVersion(defaultRun, defaultSource))
        .isEqualTo(new StepResult.Continue(new CalcVersionStep.Output("3.0.0", true)));
    GenerationRun billingRun = queueRun(billing, T2);
    assertThat(calcVersion(billingRun, billing))
        .isEqualTo(new StepResult.Continue(new CalcVersionStep.Output("5.0.0", true)));

    // The mcp tag alone gives 5.0.0 above. A higher billing sdk tag must be read too: 6.0.0 ->
    // 7.0.0.
    vcs.createTag(repo, "billing/sdk/v6.0.0", head);
    GenerationRun billingAgain = queueRun(billing, T3);
    assertThat(calcVersion(billingAgain, billing))
        .isEqualTo(new StepResult.Continue(new CalcVersionStep.Output("7.0.0", true)));

    // A higher default tag is not billing's: billing still continues from 6.0.0.
    vcs.createTag(repo, "sdk/v9.0.0", head);
    GenerationRun billingLast = queueRun(billing, T3.plusSeconds(60));
    assertThat(calcVersion(billingLast, billing))
        .isEqualTo(new StepResult.Continue(new CalcVersionStep.Output("7.0.0", true)));
  }

  @Test
  void finalize_sameVersionInTwoSources_bothRecorded() throws Exception {
    assertThat(finalize(releasingRun(defaultSource, "1.0.0"), defaultSource))
        .isEqualTo(new StepResult.Continue(new FinalizeStep.Output("1.0.0", true)));
    assertThat(finalize(releasingRun(billing, "1.0.0"), billing))
        .isEqualTo(new StepResult.Continue(new FinalizeStep.Output("1.0.0", true)));

    assertThat(sdkVersions.findByProjectIdOrderByCreatedAtDesc(project.getId()))
        .hasSize(2)
        .extracting(SdkVersion::getSpecSourceId)
        .containsExactlyInAnyOrder(defaultSource.getId(), billing.getId());
  }

  @Test
  void finalize_duplicateInOneSource_isAlreadyReleased() throws Exception {
    finalize(releasingRun(billing, "1.0.0"), billing);

    GenerationRun again = releasingRun(billing, "1.0.0");
    assertThat(finalize(again, billing))
        .isEqualTo(new StepResult.Continue(new FinalizeStep.Output("1.0.0", false)));

    assertThat(reload(again.getId()).getStatus()).isEqualTo(RunStatus.SUCCESS);
    assertThat(sdkVersions.countBySpecSourceId(billing.getId())).isEqualTo(1);
    assertThat(sdkVersions.countBySpecSourceId(defaultSource.getId())).isZero();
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
        new FetchSpecStep(runs, transactions, mock(FeatureFlags.class))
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

  @Test
  void defaultSource_outputIdenticalToV1() throws IOException {
    configureNames();
    config.setOutputs(
        new ArrayList<>(List.of(OutputKind.SDK, OutputKind.CLI, OutputKind.MCP, OutputKind.DOCS)));
    config.setSdkLanguages(new ArrayList<>(List.of("typescript", "python", "java")));
    ApiModel model = FixtureSpecs.load("petstore");
    GenerationRun run = generationRun(defaultSource, model);
    RecordingLog log = new RecordingLog();

    StepResult result =
        generatorsStep(new GeneratorRegistry()).execute(generationContext(run, defaultSource, log));

    // The v1 output, built without the step: each generator runs directly with v1's names.
    String npm = repo.substring(repo.indexOf('/') + 1);
    PackageNames v1 =
        new PackageNames(
            "acme",
            npm,
            "api-pets",
            "dev.acme",
            "api-client",
            null,
            null,
            "dev.acme",
            "api-kotlin");
    GeneratorContext v1Context =
        new GeneratorContext(
                ".emitkit/", "1.2.0", v1, List.of("typescript", "python", "java"), Optional.empty())
            .withOptions(new GeneratorOptions(null, false, Set.of()));
    GeneratorRegistry registry = new GeneratorRegistry();
    Map<String, String> expected = new TreeMap<>();
    int expectedCount = 0;
    for (GeneratorId id :
        List.of(
            GeneratorId.TS_SDK,
            GeneratorId.PY_SDK,
            GeneratorId.JAVA_SDK,
            GeneratorId.WORKFLOWS,
            GeneratorId.CLI,
            GeneratorId.MCP,
            GeneratorId.DOCS)) {
      for (GeneratedFile file : registry.require(id).generate(model, v1Context)) {
        expected.put(file.path(), file.content());
        expectedCount++;
      }
    }

    Map<String, String> written = written(run.getId());
    assertThat(expectedCount)
        .as("no two generators write the same path")
        .isEqualTo(expected.size());
    assertThat(written)
        .isNotEmpty()
        .containsKeys(
            ".emitkit/sdk/typescript/package.json", ".github/workflows/emitkit-publish-npm.yml");
    assertThat(written).isEqualTo(expected);
    assertThat(result).isInstanceOf(StepResult.Continue.class);
    Object output = ((StepResult.Continue) result).output();
    assertThat(output).isInstanceOf(RunGeneratorsStep.Output.class);
    assertThat(((RunGeneratorsStep.Output) output).fileCount()).isEqualTo(expectedCount);
    assertThat(log.infos).isEmpty();
  }

  @Test
  void secondSource_writesUnderSlug() throws IOException {
    configureNames();
    config.setOutputs(new ArrayList<>(List.of(OutputKind.SDK, OutputKind.CLI)));
    config.setSdkLanguages(new ArrayList<>(List.of("typescript", "python")));
    GenerationRun run = generationRun(billing, FixtureSpecs.load("petstore"));
    RecordingLog log = new RecordingLog();

    generatorsStep(new GeneratorRegistry()).execute(generationContext(run, billing, log));

    Map<String, String> written = written(run.getId());
    assertThat(written).containsKey(".emitkit/billing/sdk/typescript/package.json");
    assertThat(written.keySet())
        .allSatisfy(path -> assertThat(path).startsWith(".emitkit/billing/"));
    assertThat(written.keySet()).noneMatch(path -> path.startsWith(".github/"));
    // The workflow files are shared: they are dropped, and the log says how many.
    assertThat(log.infos).hasSize(1);
    assertThat(log.infos.getFirst())
        .matches(
            "skipped [1-9][0-9]* shared file\\(s\\) outside \\.emitkit/billing/"
                + ": \\.github workflows are written only for the default source");
  }

  @Test
  void packageSuffix_appendedToNpmPypiAndMavenNames() throws IOException {
    configureNames();
    config.setOutputs(new ArrayList<>(List.of(OutputKind.CLI)));
    billing.setPackageSuffix("billing");
    List<GeneratorContext> seen = new ArrayList<>();
    GenerationRun run = generationRun(billing, FixtureSpecs.load("petstore"));

    generatorsStep(new GeneratorRegistry(List.of(capturingCli(seen))))
        .execute(generationContext(run, billing, RunLogger.NOOP));

    String npm = repo.substring(repo.indexOf('/') + 1);
    assertThat(seen).hasSize(1);
    assertThat(seen.getFirst().names())
        .isEqualTo(
            new PackageNames(
                "acme",
                npm + "-billing",
                "api-pets-billing",
                "dev.acme",
                "api-client-billing",
                null,
                null,
                "dev.acme",
                "api-kotlin-billing"));
  }

  @Test
  void packageSuffix_leavesUnsetNamesNull() throws IOException {
    config.setNpmScope("acme");
    config.setOutputs(new ArrayList<>(List.of(OutputKind.CLI)));
    billing.setPackageSuffix("billing");
    List<GeneratorContext> seen = new ArrayList<>();
    GenerationRun run = generationRun(billing, FixtureSpecs.load("petstore"));

    generatorsStep(new GeneratorRegistry(List.of(capturingCli(seen))))
        .execute(generationContext(run, billing, RunLogger.NOOP));

    String npm = repo.substring(repo.indexOf('/') + 1);
    assertThat(seen).hasSize(1);
    PackageNames names = seen.getFirst().names();
    assertThat(names.npmName()).isEqualTo(npm + "-billing");
    // The project never set these, so a suffix has nothing to append to.
    assertThat(names.pypiName()).isNull();
    assertThat(names.mavenArtifactId()).isNull();
    assertThat(names.kotlinArtifactId()).isNull();
  }

  @Test
  void packageSuffix_realGeneratorsAcceptSuffixedNames() throws IOException {
    configureNames();
    config.setOutputs(new ArrayList<>(List.of(OutputKind.SDK)));
    config.setSdkLanguages(new ArrayList<>(List.of("typescript", "python", "java", "kotlin")));
    billing.setPackageSuffix("billing");
    String npm = repo.substring(repo.indexOf('/') + 1);
    GenerationRun run = generationRun(billing, FixtureSpecs.load("petstore"));

    StepResult result =
        generatorsStep(new GeneratorRegistry())
            .execute(generationContext(run, billing, RunLogger.NOOP));

    assertThat(result).isInstanceOf(StepResult.Continue.class);
    Map<String, String> written = written(run.getId());
    assertThat(written.get(".emitkit/billing/sdk/typescript/package.json"))
        .contains("\"@acme/" + npm + "-billing\"");
    assertThat(written.get(".emitkit/billing/sdk/python/pyproject.toml"))
        .contains("api-pets-billing");
    assertThat(written.get(".emitkit/billing/sdk/java/build.gradle.kts"))
        .contains("artifactId = \"api-client-billing\"");
    assertThat(written.get(".emitkit/billing/sdk/kotlin/settings.gradle.kts"))
        .contains("api-kotlin-billing");
  }

  @Test
  void packageSuffixNull_namesUnchangedFromV1() throws IOException {
    configureNames();
    config.setOutputs(new ArrayList<>(List.of(OutputKind.CLI)));
    List<GeneratorContext> seen = new ArrayList<>();
    GenerationRun run = generationRun(billing, FixtureSpecs.load("petstore"));

    generatorsStep(new GeneratorRegistry(List.of(capturingCli(seen))))
        .execute(generationContext(run, billing, RunLogger.NOOP));

    String npm = repo.substring(repo.indexOf('/') + 1);
    assertThat(seen).hasSize(1);
    assertThat(seen.getFirst().names())
        .isEqualTo(
            new PackageNames(
                "acme",
                npm,
                "api-pets",
                "dev.acme",
                "api-client",
                null,
                null,
                "dev.acme",
                "api-kotlin"));
  }

  /** Gives the project's config the package coordinates the names tests expect. */
  private void configureNames() {
    config.setNpmScope("acme");
    config.setPypiName("api-pets");
    config.setMavenGroupId("dev.acme");
    config.setMavenArtifactId("api-client");
    config.setKotlinGroupId("dev.acme");
    config.setKotlinArtifactId("api-kotlin");
  }

  /** A run of the project on {@code source}, generating from {@code model}. */
  private GenerationRun generationRun(SpecSource source, ApiModel model) {
    SpecSnapshot snapshot =
        snapshots.saveAndFlush(
            new SpecSnapshot(
                null,
                project.getId(),
                "hash-" + SEQUENCE.incrementAndGet(),
                "raw",
                ApiModelJson.toJson(model),
                "1.0.0"));
    GenerationRun run = queueRun(source, T1);
    run.setSpecSnapshotId(snapshot.getId());
    run.setSdkVersion("1.2.0");
    return runs.saveAndFlush(run);
  }

  /** RUN_GENERATORS with the given registry, no AI key and no direct publish. */
  private RunGeneratorsStep generatorsStep(GeneratorRegistry registry) {
    return new RunGeneratorsStep(
        registry,
        snapshots,
        new WorkDir(workRoot),
        mock(SecretCipher.class),
        new ChatModelFactory(new AiProperties("gemini-test", Duration.ofSeconds(30), 1)),
        mock(FeatureFlags.class),
        mock(ProjectPublishTargetRepository.class),
        runs,
        mock(LintResultRepository.class),
        mock(PlatformTransactionManager.class));
  }

  private RunContext generationContext(GenerationRun run, SpecSource source, RunLogger log) {
    return new RunContext(
        run,
        project,
        config,
        () -> {
          throw new UnsupportedOperationException("no VCS in this step");
        },
        log,
        new CancellationRegistry(runs),
        source);
  }

  /** A CLI generator that records the context it runs with, and writes one file under it. */
  private static Generator capturingCli(List<GeneratorContext> seen) {
    return new Generator() {
      @Override
      public GeneratorId id() {
        return GeneratorId.CLI;
      }

      @Override
      public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
        seen.add(ctx);
        return List.of(
            new GeneratedFile(ctx.outputDir() + "cli/out.txt", "generated", FileKind.GENERATED));
      }
    };
  }

  /** The files a run wrote to its work dir, by repo-relative path. */
  private Map<String, String> written(String runId) throws IOException {
    Path filesDir = new WorkDir(workRoot).filesDir(runId);
    Map<String, String> files = new TreeMap<>();
    try (Stream<Path> paths = Files.walk(filesDir)) {
      for (Path file : paths.filter(Files::isRegularFile).toList()) {
        files.put(
            filesDir.relativize(file).toString().replace('\\', '/'),
            Files.readString(file, StandardCharsets.UTF_8));
      }
    }
    return files;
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

  /** A released version of one source, recorded as FINALIZE records it. */
  private void recordRelease(SpecSource source, String version) {
    GenerationRun previous = queueRun(source, T0);
    SdkVersion release =
        new SdkVersion(
            null, project.getId(), version, previous.getId(), ChangeType.MINOR, "", null);
    release.setSpecSourceId(source.getId());
    sdkVersions.saveAndFlush(release);
  }

  /**
   * FETCH_SPEC, PARSE_SPEC and DIFF_SPEC of a queued run, then CALC_VERSION, whose result it
   * returns.
   */
  private StepResult calcVersion(GenerationRun run, SpecSource source) throws Exception {
    String id = run.getId();
    runStep(new FetchSpecStep(runs, transactions, mock(FeatureFlags.class)), id, source);
    runStep(new ParseSpecStep(runs, snapshots, transactions), id, source);
    runStep(new DiffSpecStep(runs, snapshots, transactions), id, source);
    return runStep(new CalcVersionStep(runs, snapshots, sdkVersions, transactions), id, source);
  }

  /**
   * Runs one step on a run and keeps its output on the run, as the pipeline does for the next step.
   */
  private StepResult runStep(PipelineStep step, String runId, SpecSource source) throws Exception {
    StepResult result = step.execute(context(reload(runId), source, () -> vcs));
    if (result instanceof StepResult.Continue continued) {
      GenerationRun run = reload(runId);
      run.setStepOutputs(StepOutputs.with(run.getStepOutputs(), step.name(), continued.output()));
      runs.saveAndFlush(run);
    }
    return result;
  }

  /** A queued run of {@code source} that CALC_VERSION has left as a change to {@code version}. */
  private GenerationRun releasingRun(SpecSource source, String version) {
    GenerationRun run = queueRun(source, T1);
    run.setSdkVersion(version);
    run.setChangeType(ChangeType.MINOR);
    run.setStepOutputs(
        StepOutputs.with("{}", CALC_VERSION, new CalcVersionStep.Output(version, true)));
    return runs.saveAndFlush(run);
  }

  /** FINALIZE of a run, whose result it returns. */
  private StepResult finalize(GenerationRun run, SpecSource source) throws Exception {
    return new FinalizeStep(
            new WorkDir(workRoot),
            runs,
            sdkVersions,
            transactions,
            new RunEvents(mock(DomainEventPublisher.class), projects))
        .execute(context(reload(run.getId()), source, () -> vcs));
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
    steps.add(new FetchSpecStep(runs, transactions, mock(FeatureFlags.class)));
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

  /** Keeps a run's info lines, so a test can check what the run told its users. */
  private static final class RecordingLog implements RunLogger {

    final List<String> infos = new ArrayList<>();

    @Override
    public void info(String message) {
      infos.add(message);
    }

    @Override
    public void warn(String message) {}

    @Override
    public void error(String message) {}

    @Override
    public void mask(String secret) {}

    @Override
    public void step(StepName step) {}

    @Override
    public void flush() {}

    @Override
    public void done() {}
  }

  /** Boots JPA and Flyway against the container, with the domain's entities and repositories. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  @EntityScan("dev.emitkit.domain")
  @EnableJpaRepositories("dev.emitkit.domain")
  static class TestApp {}
}
