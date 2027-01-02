package dev.emitkit.worker.steps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.emitkit.ai.AiProperties;
import dev.emitkit.ai.ChatModelFactory;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.secret.SecretCipher;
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
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishCredential;
import dev.emitkit.domain.PublishCredentialRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ApiModelJson;
import dev.emitkit.spec.model.Info;
import dev.emitkit.worker.pipeline.CancellationRegistry;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.RunLogger;
import dev.emitkit.worker.pipeline.StepResult;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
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

/**
 * RUN_GENERATORS against PostgreSQL 18: which generators the run publishes directly. The real
 * target query decides which rows count; a fake generator captures the options it was given.
 */
@SpringBootTest(
    classes = RunGeneratorsStepDirectPublishTest.TestApp.class,
    properties = {
      "spring.jpa.hibernate.ddl-auto=validate",
      "spring.flyway.enabled=true",
      "emitkit.vault.cipher=local"
    })
@Testcontainers
class RunGeneratorsStepDirectPublishTest {

  private static final Instant T = Instant.parse("2026-11-03T10:00:00Z");
  private static final AtomicLong SEQUENCE = new AtomicLong();

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6-alpine");

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private SpecSnapshotRepository snapshots;
  @Autowired private SpecSourceRepository sources;
  @Autowired private PublishCredentialRepository credentials;
  @Autowired private ProjectPublishTargetRepository targets;
  @Autowired private SecretCipher cipher;

  @TempDir Path workRoot;

  private final FeatureFlags flags = mock(FeatureFlags.class);
  private final List<GeneratorContext> contexts = Collections.synchronizedList(new ArrayList<>());

  private Organization org;
  private Project project;
  private ProjectConfig config;
  private SpecSource sourceA;
  private SpecSource sourceB;
  private PublishCredential npm;
  private PublishCredential pypi;
  private PublishCredential maven;

  @BeforeEach
  void seed() {
    long n = SEQUENCE.incrementAndGet();
    User creator =
        users.saveAndFlush(
            new User(null, n, "user" + n, "User " + n, "user" + n + "@example.com", "https://a"));
    org =
        orgs.saveAndFlush(
            new Organization(null, "github", "org-" + n, "org" + n, "Org " + n, false, null));
    project =
        projects.saveAndFlush(
            new Project(
                null,
                org.getId(),
                "acme/PetStore-" + n,
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                creator.getId()));
    config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, creator.getId()));
    config.setOutputs(new ArrayList<>(List.of(OutputKind.CLI)));
    config.setSdkLanguages(new ArrayList<>());
    configs.saveAndFlush(config);
    sourceA = source("billing", n);
    sourceB = source("orders", n);
    npm = credential(PublishRegistry.NPM, creator, n);
    pypi = credential(PublishRegistry.PYPI, creator, n);
    maven = credential(PublishRegistry.MAVEN_CENTRAL, creator, n);
  }

  @Test
  void enabledTargetForSource_passedAsDirectPublish() {
    when(flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, org.getId())).thenReturn(true);
    target(sourceA, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE, true);
    target(sourceA, PublishGenerator.PYTHON, pypi, PublishMode.ON_MERGE, true);
    target(sourceA, PublishGenerator.JAVA, maven, PublishMode.ON_MERGE, true);

    execute(runFor(sourceA.getId()), targets);

    assertThat(direct())
        .containsExactlyInAnyOrder(GeneratorId.TS_SDK, GeneratorId.PY_SDK, GeneratorId.JAVA_SDK);
  }

  @Test
  void disabledTarget_notPassed() {
    when(flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, org.getId())).thenReturn(true);
    target(sourceA, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE, false);
    target(sourceA, PublishGenerator.PYTHON, pypi, PublishMode.ON_MERGE, true);

    execute(runFor(sourceA.getId()), targets);

    assertThat(direct()).containsExactly(GeneratorId.PY_SDK);
  }

  @Test
  void manualTarget_passedToo() {
    when(flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, org.getId())).thenReturn(true);
    target(sourceA, PublishGenerator.PYTHON, pypi, PublishMode.MANUAL, true);

    execute(runFor(sourceA.getId()), targets);

    assertThat(direct()).containsExactly(GeneratorId.PY_SDK);
  }

  @Test
  void kotlinTarget_contributesNothing() {
    when(flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, org.getId())).thenReturn(true);
    target(sourceA, PublishGenerator.KOTLIN, maven, PublishMode.ON_MERGE, true);
    target(sourceA, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE, true);

    execute(runFor(sourceA.getId()), targets);

    assertThat(direct()).containsExactly(GeneratorId.TS_SDK);
  }

  @Test
  void runWithoutSpecSourceId_passesEmptySet() {
    when(flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, org.getId())).thenReturn(true);
    ProjectPublishTargetRepository unused = mock(ProjectPublishTargetRepository.class);

    execute(runFor(null), unused);

    assertThat(direct()).isEmpty();
    verifyNoInteractions(unused);
  }

  @Test
  void flagOffForOrg_passesEmptySet() {
    // The mock's default answer for the flag is false.
    target(sourceA, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE, true);

    execute(runFor(sourceA.getId()), targets);

    assertThat(direct()).isEmpty();
  }

  @Test
  void otherSourcesTargets_notPassed() {
    when(flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, org.getId())).thenReturn(true);
    target(sourceB, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE, true);

    execute(runFor(sourceA.getId()), targets);

    assertThat(direct()).isEmpty();
  }

  /** Runs RUN_GENERATORS for {@code run} with the given target repository. */
  private void execute(GenerationRun run, ProjectPublishTargetRepository repo) {
    RunGeneratorsStep step =
        new RunGeneratorsStep(
            new GeneratorRegistry(List.of(capturingCli())),
            snapshots,
            new WorkDir(workRoot),
            cipher,
            new ChatModelFactory(new AiProperties("gemini-test", Duration.ofSeconds(30), 1)),
            flags,
            repo,
            runs,
            mock(LintResultRepository.class),
            mock(PlatformTransactionManager.class));
    StepResult result =
        step.execute(
            new RunContext(
                run,
                project,
                config,
                () -> {
                  throw new UnsupportedOperationException("no VCS in this step");
                },
                RunLogger.NOOP,
                new CancellationRegistry(runs),
                sources.findDefault(project.getId()).orElseThrow()));
    assertThat(result).isInstanceOf(StepResult.Continue.class);
  }

  /** The options the run's generator context carried. */
  private Set<GeneratorId> direct() {
    assertThat(contexts).hasSize(1);
    return contexts.getFirst().options().directPublishGenerators();
  }

  private Generator capturingCli() {
    return new Generator() {
      @Override
      public GeneratorId id() {
        return GeneratorId.CLI;
      }

      @Override
      public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
        contexts.add(ctx);
        return List.of(new GeneratedFile("cli/out.txt", "generated", FileKind.GENERATED));
      }
    };
  }

  /** A saved run of the project on {@code specSourceId}, with a spec snapshot to read. */
  private GenerationRun runFor(String specSourceId) {
    ApiModel model =
        new ApiModel(
            new Info("Petstore", "1.0.0", null, null),
            List.of(),
            Map.of(),
            List.of(),
            List.of(),
            Map.of());
    SpecSnapshot snapshot =
        snapshots.saveAndFlush(
            new SpecSnapshot(
                null,
                project.getId(),
                "hash-" + SEQUENCE.incrementAndGet(),
                "raw",
                ApiModelJson.toJson(model),
                "1.0.0"));
    GenerationRun run =
        new GenerationRun(null, project.getId(), config.getId(), RunTrigger.MANUAL, false, T);
    run.setSpecSnapshotId(snapshot.getId());
    run.setSpecSourceId(specSourceId);
    run.setSdkVersion("1.2.0");
    return runs.saveAndFlush(run);
  }

  private SpecSource source(String slug, long n) {
    return sources.saveAndFlush(
        new SpecSource(
            null,
            project.getId(),
            slug + "-" + n,
            slug,
            SpecSourceKind.REPO_FILE,
            slug + ".yaml",
            null));
  }

  private PublishCredential credential(PublishRegistry registry, User creator, long n) {
    return credentials.saveAndFlush(
        new PublishCredential(
            null,
            org.getId(),
            registry,
            registry.name().toLowerCase() + "-" + n,
            "ciphertext-not-read-here",
            "{}",
            creator.getId()));
  }

  private void target(
      SpecSource source,
      PublishGenerator generator,
      PublishCredential credential,
      PublishMode mode,
      boolean enabled) {
    ProjectPublishTarget target =
        new ProjectPublishTarget(
            null, project.getId(), source.getId(), generator, credential.getId(), mode);
    target.setEnabled(enabled);
    targets.saveAndFlush(target);
  }

  /** Boots JPA and Flyway against the container, with the domain's entities and repositories. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  @EntityScan("dev.emitkit.domain")
  @EnableJpaRepositories("dev.emitkit.domain")
  static class TestApp {}
}
