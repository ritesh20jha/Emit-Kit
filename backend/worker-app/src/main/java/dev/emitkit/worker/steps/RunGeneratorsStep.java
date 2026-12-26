package dev.emitkit.worker.steps;

import dev.emitkit.ai.ChatModelFactory;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.StepName;
import dev.emitkit.gen.core.DocsAiAssistant;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.GeneratorOptions;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ApiModelJson;
import dev.emitkit.worker.pipeline.CancelledException;
import dev.emitkit.worker.pipeline.PipelineStep;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.RunLogger;
import dev.emitkit.worker.pipeline.StepResult;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Runs the selected generators in parallel and writes their files to the work dir (spec v1 §5.1
 * step 7). Only the docs generator uses AI, and only when the project has a key.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.worker.pipeline", name = "enabled", havingValue = "true")
public final class RunGeneratorsStep implements PipelineStep {

  private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);

  private final GeneratorRegistry registry;
  private final SpecSnapshotRepository snapshots;
  private final WorkDir workDir;
  private final SecretCipher cipher;
  private final ChatModelFactory chatModels;
  private final FeatureFlags flags;
  private final ProjectPublishTargetRepository targets;

  @Autowired
  public RunGeneratorsStep(
      GeneratorRegistry registry,
      SpecSnapshotRepository snapshots,
      WorkDir workDir,
      SecretCipher cipher,
      ChatModelFactory chatModels,
      FeatureFlags flags,
      ProjectPublishTargetRepository targets) {
    this.registry = registry;
    this.snapshots = snapshots;
    this.workDir = workDir;
    this.cipher = cipher;
    this.chatModels = chatModels;
    this.flags = flags;
    this.targets = targets;
  }

  @Override
  public StepName name() {
    return StepName.RUN_GENERATORS;
  }

  @Override
  public StepResult execute(RunContext ctx) {
    GenerationRun run = ctx.run();
    ProjectConfig config = ctx.config();
    List<GeneratorId> selected =
        GeneratorSelection.select(config.getOutputs(), config.getSdkLanguages());
    ApiModel model = apiModel(run);
    Optional<DocsAiAssistant> ai =
        selected.contains(GeneratorId.DOCS) ? assistant(config, ctx.log()) : Optional.empty();
    String outputDir = OutputLayout.outputDir(config.getOutputDir(), ctx.source());
    GeneratorContext generatorCtx =
        new GeneratorContext(
                outputDir,
                run.getSdkVersion(),
                names(ctx.project(), config, ctx.source()),
                config.getSdkLanguages(),
                ai)
            .withOptions(options(ctx.project(), config, run));
    List<GeneratedFile> files = generate(selected, model, generatorCtx, ctx);
    if (!ctx.source().isDefault()) {
      files = withinSourceDir(files, outputDir, ctx.log());
    }
    String generationId = Ids.newUlid();
    workDir.write(run.getId(), generationId, files);
    return new StepResult.Continue(new Output(files.size(), generationId));
  }

  public record Output(int fileCount, String generationId) {}

  private ApiModel apiModel(GenerationRun run) {
    SpecSnapshot snapshot =
        Optional.ofNullable(run.getSpecSnapshotId())
            .flatMap(snapshots::findById)
            .orElseThrow(() -> new AppException(ErrorCode.SPEC_NOT_FOUND, "no spec snapshot"));
    return ApiModelJson.fromJson(snapshot.getApiModel());
  }

  private Optional<DocsAiAssistant> assistant(ProjectConfig config, RunLogger log) {
    String encrypted = config.getAiApiKeyEnc();
    if (encrypted == null || encrypted.isBlank()) {
      return Optional.empty();
    }
    try {
      String key =
          cipher.decrypt(
              encrypted, new SecretContext("project_configs", "ai_api_key_enc", config.getId()));
      log.mask(key);
      return Optional.of(
          chatModels.docsAssistant(config.getAiProvider(), config.getAiModel(), key));
    } catch (TransientException | CancelledException e) {
      throw e;
    } catch (RuntimeException e) {
      log.warn("AI assistant unavailable, docs use templates: " + e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  /**
   * The package coordinates of the run. A source with a package suffix appends it to the npm, PyPI,
   * Maven and Kotlin artifact names, so two sources can publish side by side. The scopes and group
   * ids stay as configured.
   */
  private static PackageNames names(Project project, ProjectConfig config, SpecSource source) {
    String repo = project.getRepoFullName();
    String suffix = source.getPackageSuffix();
    return new PackageNames(
        config.getNpmScope(),
        withSuffix(npmName(repo.substring(repo.lastIndexOf('/') + 1)), suffix),
        withSuffix(config.getPypiName(), suffix),
        config.getMavenGroupId(),
        withSuffix(config.getMavenArtifactId(), suffix),
        config.getGoModulePath(),
        config.getNugetPackageId(),
        config.getKotlinGroupId(),
        withSuffix(config.getKotlinArtifactId(), suffix));
  }

  /** The name with {@code -suffix} appended. A null name or suffix leaves the name as it is. */
  private static String withSuffix(String name, String suffix) {
    return name == null || suffix == null ? name : name + "-" + suffix;
  }

  /**
   * The files under a non-default source's own directory. The workflow and docs-site generators
   * write to the repository's {@code .github/} directory whatever the source, so a run on another
   * source would replace the default source's publish workflow, and an {@code sdk/v*} tag would
   * publish the other source's package. Those shared files are skipped, and the log says how many.
   */
  private static List<GeneratedFile> withinSourceDir(
      List<GeneratedFile> files, String outputDir, RunLogger log) {
    List<GeneratedFile> kept =
        files.stream().filter(file -> file.path().startsWith(outputDir)).toList();
    int skipped = files.size() - kept.size();
    if (skipped > 0) {
      log.info(
          "skipped "
              + skipped
              + " shared file(s) outside "
              + outputDir
              + ": .github workflows are written only for the default source");
    }
    return kept;
  }

  /**
   * Test generation also needs the SDK_TESTS flag on for the project's org. The direct-publish set
   * comes from the enabled targets of the run's spec source.
   */
  private GeneratorOptions options(Project project, ProjectConfig config, GenerationRun run) {
    boolean generateTests =
        config.isGenerateTests() && flags.isEnabled(FeatureFlag.SDK_TESTS, project.getOrgId());
    return new GeneratorOptions(
        config.getDocsSiteBasePath(), generateTests, directPublishGenerators(project, run));
  }

  /**
   * The generators the run publishes directly: those of the enabled targets of its spec source, in
   * any mode. Empty when the run has no spec source id or when DIRECT_PUBLISH is off for the org,
   * so turning the flag off brings the workflow files back.
   */
  private Set<GeneratorId> directPublishGenerators(Project project, GenerationRun run) {
    String specSourceId = run.getSpecSourceId();
    if (specSourceId == null || !flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, project.getOrgId())) {
      return Set.of();
    }
    return targets.findBySpecSourceIdAndEnabledTrue(specSourceId).stream()
        .map(target -> directPublishOf(target.getGenerator()))
        .flatMap(Optional::stream)
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * The workflow-emitting generator a publish target replaces, if any. KOTLIN maps to nothing: v1
   * has no Kotlin publish workflow, so there is nothing to omit.
   */
  private static Optional<GeneratorId> directPublishOf(PublishGenerator generator) {
    return switch (generator) {
      case TYPESCRIPT -> Optional.of(GeneratorId.TS_SDK);
      case PYTHON -> Optional.of(GeneratorId.PY_SDK);
      case JAVA -> Optional.of(GeneratorId.JAVA_SDK);
      case KOTLIN -> Optional.empty();
    };
  }

  private static String npmName(String repoName) {
    String name =
        repoName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._~-]", "-").replaceAll("^[._]+", "");
    return name.isEmpty() ? "sdk" : name;
  }

  private List<GeneratedFile> generate(
      List<GeneratorId> selected, ApiModel model, GeneratorContext generatorCtx, RunContext ctx) {
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    Map<GeneratorId, Future<List<GeneratedFile>>> futures = new EnumMap<>(GeneratorId.class);
    try {
      for (GeneratorId id : selected) {
        Generator generator = registry.require(id);
        futures.put(id, executor.submit(() -> generator.generate(model, generatorCtx)));
      }
      return awaitAll(futures, ctx).values().stream().flatMap(List::stream).toList();
    } finally {
      futures.values().forEach(future -> future.cancel(true));
      executor.shutdownNow();
    }
  }

  private Map<GeneratorId, List<GeneratedFile>> awaitAll(
      Map<GeneratorId, Future<List<GeneratedFile>>> futures, RunContext ctx) {
    Map<GeneratorId, List<GeneratedFile>> done = new EnumMap<>(GeneratorId.class);
    try {
      while (done.size() < futures.size()) {
        ctx.checkCancelled();
        futures.forEach((id, future) -> {
          if (!done.containsKey(id) && future.isDone()) {
            done.put(id, resultOf(id, future));
          }
        });
        if (done.size() < futures.size()) {
          Thread.sleep(POLL_INTERVAL);
        }
      }
    } catch (InterruptedException e) {
      // A shutdown interrupt is not a user cancel (that comes from checkCancelled): retry the run.
      Thread.currentThread().interrupt();
      throw new TransientException(ErrorCode.INTERNAL, "interrupted while generating", Map.of(), e);
    }
    return done;
  }

  /**
   * A finished generator's files. A cancel, a transient failure or a {@code TEMPLATE_LIMIT} failure
   * propagates as is; any other failure is named as {@code GENERATOR_ERROR}.
   */
  private static List<GeneratedFile> resultOf(GeneratorId id, Future<List<GeneratedFile>> future) {
    if (future.state() == Future.State.SUCCESS) {
      return future.resultNow();
    }
    Throwable cause = future.exceptionNow();
    if (cause instanceof CancelledException || cause instanceof TransientException) {
      throw (RuntimeException) cause;
    }
    if (cause instanceof AppException app && app.code() == ErrorCode.TEMPLATE_LIMIT) {
      throw app;
    }
    String detail =
        cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
    throw new AppException(
        ErrorCode.GENERATOR_ERROR, "generator " + id + " failed: " + detail, Map.of(), cause);
  }
}
