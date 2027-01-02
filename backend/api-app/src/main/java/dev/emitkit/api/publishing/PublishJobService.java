package dev.emitkit.api.publishing;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Queues publish jobs for a run. One rule covers every path: a job for a run and target is active
 * while it is QUEUED or RUNNING, and a merge never queues a second job for a pair that has any job.
 * Every path locks the run row first, then reads the targets, so two callers cannot both insert.
 */
@Service
public class PublishJobService {

  private final FeatureFlags flags;
  private final ProjectRepository projects;
  private final GenerationRunRepository runs;
  private final SpecSourceRepository sources;
  private final ProjectPublishTargetRepository targets;
  private final PublishJobRecordRepository jobs;
  private final PublishJobPublisher publisher;

  public PublishJobService(
      FeatureFlags flags,
      ProjectRepository projects,
      GenerationRunRepository runs,
      SpecSourceRepository sources,
      ProjectPublishTargetRepository targets,
      PublishJobRecordRepository jobs,
      PublishJobPublisher publisher) {
    this.flags = flags;
    this.projects = projects;
    this.runs = runs;
    this.sources = sources;
    this.targets = targets;
    this.jobs = jobs;
    this.publisher = publisher;
  }

  /**
   * Queues one job for each enabled ON_MERGE target of the run's spec source that has no job for
   * this run yet, and sends each job after the commit. Called once per merge delivery, whether or
   * not it created a tag, so a delivery that died after the tag was created still queues. Does
   * nothing while {@code DIRECT_PUBLISH} is off for the project's organization, and for a deleted
   * project.
   *
   * @param run the merged run, as the webhook loaded it
   * @throws AppException with {@link ErrorCode#NOT_FOUND} if the run or its spec source is missing
   */
  @Transactional
  public void enqueueOnMerge(GenerationRun run) {
    Project project = projects.findById(run.getProjectId()).orElse(null);
    if (project == null || !flags.isEnabled(FeatureFlag.DIRECT_PUBLISH, project.getOrgId())) {
      return;
    }
    GenerationRun locked = lockRun(run.getId());
    List<String> queued = new ArrayList<>();
    for (ProjectPublishTarget target : enabledTargetsOf(specSourceIdOf(locked))) {
      if (target.getMode() == PublishMode.ON_MERGE
          && !jobs.existsByRunIdAndTargetId(locked.getId(), target.getId())) {
        queued.add(insertQueued(locked.getId(), target.getId()));
      }
    }
    for (String jobId : queued) {
      publisher.publishAfterCommit(jobId);
    }
  }

  /** Locks the run row until the transaction ends. Every queueing path starts here. */
  private GenerationRun lockRun(String runId) {
    return runs.findByIdForUpdate(runId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "run not found"));
  }

  /**
   * The enabled targets of a spec source, in id order, locked until the transaction ends. Call
   * after {@link #lockRun}.
   */
  private List<ProjectPublishTarget> enabledTargetsOf(String specSourceId) {
    return targets.findEnabledBySpecSourceIdForKeyShare(specSourceId);
  }

  /**
   * The spec source a run belongs to. A run with no source id belongs to its project's default
   * source, as a run written before V11 does.
   */
  private String specSourceIdOf(GenerationRun run) {
    if (run.getSpecSourceId() != null) {
      return run.getSpecSourceId();
    }
    return sources
        .findDefault(run.getProjectId())
        .map(SpecSource::getId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "spec source not found"));
  }

  /** Inserts a QUEUED job and returns its id. The flush makes a constraint failure surface here. */
  private String insertQueued(String runId, String targetId) {
    PublishJobRecord job = new PublishJobRecord(null, runId, targetId);
    jobs.saveAndFlush(job);
    return job.getId();
  }
}
