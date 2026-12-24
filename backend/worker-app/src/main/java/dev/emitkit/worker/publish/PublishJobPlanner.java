package dev.emitkit.worker.publish;

import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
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
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.worker.steps.OutputLayout;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads what one publish job publishes, and checks that the rows it depends on agree. Each failed
 * check is a {@link PermanentPublishException}, so the job ends without a retry.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
class PublishJobPlanner {

  private static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {};
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ProjectPublishTargetRepository targets;
  private final PublishCredentialRepository credentials;
  private final ProjectRepository projects;
  private final GenerationRunRepository runs;
  private final ProjectConfigRepository configs;
  private final SdkVersionRepository releases;
  private final SpecSourceRepository sources;
  private final Map<PublishRegistry, RegistryPublisher> publishers;

  PublishJobPlanner(
      ProjectPublishTargetRepository targets,
      PublishCredentialRepository credentials,
      ProjectRepository projects,
      GenerationRunRepository runs,
      ProjectConfigRepository configs,
      SdkVersionRepository releases,
      SpecSourceRepository sources,
      List<RegistryPublisher> publishers) {
    this.targets = targets;
    this.credentials = credentials;
    this.projects = projects;
    this.runs = runs;
    this.configs = configs;
    this.releases = releases;
    this.sources = sources;
    this.publishers =
        publishers.stream()
            .collect(Collectors.toMap(RegistryPublisher::registry, Function.identity()));
  }

  /**
   * What one job publishes.
   *
   * @param orgId the org that owns the project
   * @param createdBy the user whose VCS token reads the release tag
   * @param target the release, its package and its repository
   * @param publisher the publisher for the target's registry
   * @param credential the credential the publish authenticates with
   */
  record Plan(
      String orgId,
      String createdBy,
      PublishTarget target,
      RegistryPublisher publisher,
      PublishCredential credential) {}

  /** The org that owns the project of a publish target, if both rows exist. */
  Optional<String> orgIdOf(String targetId) {
    return targets
        .findById(targetId)
        .flatMap(target -> projects.findById(target.getProjectId()))
        .map(Project::getOrgId);
  }

  /**
   * Loads the plan of a claimed job.
   *
   * @throws PermanentPublishException if a row is missing or two rows disagree
   */
  Plan plan(PublishJobRecord job) {
    ProjectPublishTarget target =
        targets
            .findById(job.getTargetId())
            .orElseThrow(() -> permanent("publish target not found"));
    Project project =
        projects.findById(target.getProjectId()).orElseThrow(() -> permanent("project not found"));
    GenerationRun run = runs.findById(job.getRunId()).orElseThrow(() -> permanent("run not found"));
    if (!target.getProjectId().equals(run.getProjectId())) {
      throw permanent("target belongs to another project");
    }
    PublishCredential credential =
        credentials
            .findById(target.getCredentialId())
            .orElseThrow(() -> permanent("credential not found"));
    if (!credential.getOrgId().equals(project.getOrgId())) {
      throw permanent("credential belongs to another org");
    }
    PublishGenerator generator = target.getGenerator();
    if (credential.getRegistry() != generator.registry()) {
      throw permanent("credential registry does not match the target");
    }
    RegistryPublisher publisher = publishers.get(generator.registry());
    if (publisher == null) {
      throw permanent("no publisher for " + generator.registry());
    }
    SdkVersion release =
        releases
            .findFirstByRunId(job.getRunId())
            .orElseThrow(() -> permanent("run has no released version"));
    SpecSource source = specSource(run, target.getProjectId());
    ProjectConfig config =
        configs.findById(run.getConfigId()).orElseThrow(() -> permanent("run config not found"));

    String tag = source.tagPrefix("sdk") + release.getVersion();
    String packageDir =
        OutputLayout.outputDir(config.getOutputDir(), source) + publisher.packageSubdir(generator);
    String repo =
        project.getOutputMode() == OutputMode.SEPARATE
            ? project.getOutputRepoFullName()
            : project.getRepoFullName();
    PublishTarget publishTarget =
        new PublishTarget(
            job.getId(),
            project.getOrgId(),
            repo,
            tag,
            release.getVersion(),
            packageDir,
            metadata(credential));
    return new Plan(
        project.getOrgId(), project.getCreatedBy(), publishTarget, publisher, credential);
  }

  /** The run's spec source, or the project's default source for a run without one. */
  private SpecSource specSource(GenerationRun run, String projectId) {
    Optional<SpecSource> source =
        run.getSpecSourceId() == null
            ? sources.findDefault(projectId)
            : sources.findById(run.getSpecSourceId());
    return source.orElseThrow(() -> permanent("spec source not found"));
  }

  private static Map<String, String> metadata(PublishCredential credential) {
    try {
      return JSON.readValue(credential.getMetadata(), STRINGS);
    } catch (JacksonException e) {
      throw permanent("credential metadata is malformed");
    }
  }

  private static PermanentPublishException permanent(String message) {
    return new PermanentPublishException(message);
  }
}
