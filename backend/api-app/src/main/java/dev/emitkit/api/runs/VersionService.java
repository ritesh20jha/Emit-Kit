package dev.emitkit.api.runs;

import dev.emitkit.api.publishing.PublishStatusResponse;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The SDK versions a spec source has released. Callers check the project permission first. The list
 * reads its publish jobs in a fixed number of queries, however many versions it has.
 */
@Service
public class VersionService {

  /** The job that counts as newest: the later creation, then the larger id. */
  private static final Comparator<PublishJobRecord> NEWEST =
      Comparator.comparing(PublishJobRecord::getCreatedAt).thenComparing(PublishJobRecord::getId);

  private final SdkVersionRepository versions;
  private final ProjectRepository projects;
  private final FeatureFlags flags;
  private final PublishJobRecordRepository jobs;
  private final ProjectPublishTargetRepository targets;

  VersionService(
      SdkVersionRepository versions,
      ProjectRepository projects,
      FeatureFlags flags,
      PublishJobRecordRepository jobs,
      ProjectPublishTargetRepository targets) {
    this.versions = versions;
    this.projects = projects;
    this.flags = flags;
    this.jobs = jobs;
    this.targets = targets;
  }

  /**
   * A spec source's released versions, newest first. Each version carries the newest publish job
   * per registry of its run. Publishes are read only while {@code DIRECT_PUBLISH} is on for the
   * project's organization, so the list does not change shape with the flag.
   *
   * @param projectId the project the spec source belongs to
   * @param specSourceId the spec source whose versions are listed
   */
  @Transactional(readOnly = true)
  public List<VersionResponse> list(String projectId, String specSourceId) {
    List<SdkVersion> found = versions.findBySpecSourceIdOrderByCreatedAtDesc(specSourceId);
    Map<String, List<PublishStatusResponse>> publishes = publishesOf(projectId, found);
    return found.stream()
        .map(v ->
            new VersionResponse(
                v.getVersion(),
                v.getChangeType(),
                v.getRunId(),
                v.getChangelog(),
                v.getCreatedAt(),
                v.getId(),
                v.getSpecSourceId(),
                publishes.getOrDefault(v.getRunId(), List.of())))
        .toList();
  }

  /**
   * The newest job per registry of each run, keyed by run id. Two queries: the jobs of all the
   * runs, then their targets, which give each job its registry. Nothing is read when there are no
   * versions or the flag is off.
   */
  private Map<String, List<PublishStatusResponse>> publishesOf(
      String projectId, List<SdkVersion> found) {
    if (found.isEmpty() || !publishEnabled(projectId)) {
      return Map.of();
    }
    List<String> runIds = found.stream().map(SdkVersion::getRunId).distinct().toList();
    List<PublishJobRecord> runJobs = jobs.findByRunIdIn(runIds);
    if (runJobs.isEmpty()) {
      return Map.of();
    }
    Map<String, ProjectPublishTarget> targetsById = targetsOf(runJobs);
    Map<String, EnumMap<PublishRegistry, PublishJobRecord>> newest = new HashMap<>();
    for (PublishJobRecord job : runJobs) {
      PublishRegistry registry = targetsById.get(job.getTargetId()).getGenerator().registry();
      newest
          .computeIfAbsent(job.getRunId(), run -> new EnumMap<>(PublishRegistry.class))
          .merge(registry, job, (a, b) -> NEWEST.compare(a, b) >= 0 ? a : b);
    }
    Map<String, List<PublishStatusResponse>> result = new HashMap<>();
    newest.forEach((runId, byRegistry) ->
        result.put(
            runId,
            byRegistry.entrySet().stream().map(e -> toStatus(e.getKey(), e.getValue())).toList()));
    return result;
  }

  /**
   * The targets the jobs publish with, by id. A job always has its target: the foreign key
   * cascades.
   */
  private Map<String, ProjectPublishTarget> targetsOf(List<PublishJobRecord> runJobs) {
    List<String> targetIds =
        runJobs.stream().map(PublishJobRecord::getTargetId).distinct().toList();
    Map<String, ProjectPublishTarget> byId =
        targets.findAllById(targetIds).stream()
            .collect(Collectors.toMap(ProjectPublishTarget::getId, Function.identity()));
    for (String targetId : targetIds) {
      if (!byId.containsKey(targetId)) {
        throw new IllegalStateException("publish job has no target " + targetId);
      }
    }
    return byId;
  }

  /** Whether publishing is on for the project's organization. A missing project has none. */
  private boolean publishEnabled(String projectId) {
    return projects
        .findById(projectId)
        .map(Project::getOrgId)
        .map(orgId -> flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, orgId))
        .orElse(false);
  }

  private static PublishStatusResponse toStatus(PublishRegistry registry, PublishJobRecord job) {
    return new PublishStatusResponse(registry, job.getStatus(), job.getId(), job.getRegistryUrl());
  }
}
