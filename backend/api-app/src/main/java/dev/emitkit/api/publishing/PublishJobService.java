package dev.emitkit.api.publishing;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.ProjectAccess;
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
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.storage.ArtifactStorage;
import dev.emitkit.domain.storage.NoSuchArtifactException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Queues publish jobs for a run. One rule covers every path: a job for a run and target is active
 * while it is QUEUED or RUNNING. A merge queues nothing for a pair that has a QUEUED, RUNNING,
 * SUCCEEDED or SKIPPED job, but a FAILED job does not block it. Every path locks the run row first,
 * then reads the targets, so two callers cannot both insert.
 */
@Service
public class PublishJobService {

  private static final String VERSION_NOT_FOUND = "version not found";
  private static final String JOB_NOT_FOUND = "publish job not found";
  private static final String LOG_NOT_FOUND = "publish log not found";
  private static final String RUN_NOT_FOUND = "run not found";

  /** The states of a job that has not finished: the worker has not started it, or is running it. */
  private static final List<PublishJobStatus> ACTIVE =
      List.of(PublishJobStatus.QUEUED, PublishJobStatus.RUNNING);

  /**
   * The states of a job that stop a merge from queueing one for its pair. A FAILED job is left out:
   * a failed send or a manual publish must not cancel the merge's own publish.
   */
  private static final List<PublishJobStatus> MERGE_BLOCKING =
      List.of(
          PublishJobStatus.QUEUED,
          PublishJobStatus.RUNNING,
          PublishJobStatus.SUCCEEDED,
          PublishJobStatus.SKIPPED);

  private final FeatureFlags flags;
  private final ProjectRepository projects;
  private final GenerationRunRepository runs;
  private final SpecSourceRepository sources;
  private final ProjectPublishTargetRepository targets;
  private final PublishJobRecordRepository jobs;
  private final PublishJobPublisher publisher;
  private final SdkVersionRepository versions;
  private final ProjectAccess access;
  private final ArtifactStorage storage;

  public PublishJobService(
      FeatureFlags flags,
      ProjectRepository projects,
      GenerationRunRepository runs,
      SpecSourceRepository sources,
      ProjectPublishTargetRepository targets,
      PublishJobRecordRepository jobs,
      PublishJobPublisher publisher,
      SdkVersionRepository versions,
      ProjectAccess access,
      ArtifactStorage storage) {
    this.flags = flags;
    this.projects = projects;
    this.runs = runs;
    this.sources = sources;
    this.targets = targets;
    this.jobs = jobs;
    this.publisher = publisher;
    this.versions = versions;
    this.access = access;
    this.storage = storage;
  }

  /**
   * Queues one job for each enabled ON_MERGE target of the run's spec source that has no QUEUED,
   * RUNNING, SUCCEEDED or SKIPPED job for this run yet, and sends each job after the commit. A
   * FAILED job does not count, so a merge after a failed send queues again. Called once per merge
   * delivery, whether or not it created a tag, so a delivery that died after the tag was created
   * still queues. Does nothing while {@code DIRECT_PUBLISH} is off for the project's organization,
   * and for a deleted project.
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
    GenerationRun locked = lockRun(run.getId(), RUN_NOT_FOUND);
    List<PublishJobRecord> queued = new ArrayList<>();
    for (ProjectPublishTarget target : enabledTargetsOf(specSourceIdOf(locked))) {
      if (target.getMode() == PublishMode.ON_MERGE
          && !jobs.existsByRunIdAndTargetIdAndStatusIn(
              locked.getId(), target.getId(), MERGE_BLOCKING)) {
        queued.add(insertQueued(locked.getId(), target.getId()));
      }
    }
    for (PublishJobRecord job : queued) {
      publisher.publishAfterCommit(job.getId());
    }
  }

  /**
   * Queues a manual publish of a version, or returns the jobs already active for its targets. With
   * no {@code targetIds} every enabled target of the version's spec source is published, in either
   * mode. The list is checked whole before anything is written, so a refused request changes
   * nothing.
   *
   * <p>A QUEUED job is sent again. If the process died after its commit and before its send, no
   * other path would ever send it, and the unique index would block a new job for the pair. A
   * duplicate message is normally harmless: the worker drops a delivery for a job that is no longer
   * QUEUED. The rare exception is a broker redelivery of the duplicate ({@code redelivered=true})
   * that arrives after the worker has claimed the job. The worker runs a RUNNING job on a
   * redelivery, in case the consumer that claimed it died. A RUNNING job is returned with no
   * message. If a re-send fails, the job is left as it is and the request answers INTERNAL; only a
   * job this call inserted is marked FAILED on a failed send, and only while it is still QUEUED.
   *
   * @param versionId the version, as {@code sdk_versions.id}
   * @param targetIds the targets to publish, or null for all enabled targets of the source
   * @throws AppException with {@link ErrorCode#NOT_FOUND} for a missing or foreign version, {@link
   *     ErrorCode#FORBIDDEN} for a role without {@code RUN_TRIGGER} or for an API token, and {@link
   *     ErrorCode#VALIDATION_FAILED} for an empty list or a target that is not enabled on the
   *     source
   */
  @Transactional
  public PublishJobList publishVersion(String versionId, @Nullable List<String> targetIds) {
    SdkVersion version =
        versions
            .findById(versionId)
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, VERSION_NOT_FOUND));
    requireProject(version.getProjectId(), Permission.RUN_TRIGGER, VERSION_NOT_FOUND);
    if (OrgAccessService.currentUserIdOrNull() == null) {
      throw new AppException(ErrorCode.FORBIDDEN, "API tokens cannot publish packages");
    }
    // A run deleted after the version was read answers as the version is missing.
    GenerationRun run = lockRun(version.getRunId(), VERSION_NOT_FOUND);
    List<ProjectPublishTarget> chosen =
        chosenTargets(enabledTargetsOf(specSourceIdOf(run)), targetIds);
    List<PublishJobResponse> answers = new ArrayList<>();
    for (ProjectPublishTarget target : chosen) {
      Optional<PublishJobRecord> active =
          jobs.findByRunIdAndTargetIdAndStatusIn(run.getId(), target.getId(), ACTIVE);
      if (active.isEmpty()) {
        PublishJobRecord job = insertQueued(run.getId(), target.getId());
        publisher.publishAfterCommit(job.getId());
        answers.add(toResponse(job, target));
      } else {
        PublishJobRecord job = active.get();
        if (job.getStatus() == PublishJobStatus.QUEUED) {
          publisher.resendAfterCommit(job.getId());
        }
        answers.add(toResponse(job, target));
      }
    }
    return new PublishJobList(answers);
  }

  /** One publish job, once the caller may view its run's project. */
  @Transactional(readOnly = true)
  public PublishJobResponse job(String jobId) {
    PublishJobRecord job = requireJob(jobId);
    return toResponse(job, targetOf(job));
  }

  /**
   * The stored log of a job, as a stream the caller must close. The stream is opened before the
   * response starts, so a missing log is a problem response and not a broken body. No transaction
   * is held here: the storage call can be slow, and a pooled connection should not wait on it.
   *
   * @throws AppException with {@link ErrorCode#NOT_FOUND} when the job has no log or its object is
   *     gone
   */
  public InputStream log(String jobId) {
    PublishJobRecord job = requireJob(jobId);
    String logRef = job.getLogRef();
    if (logRef == null) {
      throw new AppException(ErrorCode.NOT_FOUND, LOG_NOT_FOUND);
    }
    try {
      return storage.get(logRef);
    } catch (NoSuchArtifactException e) {
      throw new AppException(ErrorCode.NOT_FOUND, LOG_NOT_FOUND);
    }
  }

  /**
   * The job, once the caller holds {@code RUN_VIEW} on its run's project. A missing job and a job
   * of another org answer the same way.
   */
  private PublishJobRecord requireJob(String jobId) {
    PublishJobRecord job =
        jobs.findById(jobId)
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, JOB_NOT_FOUND));
    GenerationRun run =
        runs.findById(job.getRunId())
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, JOB_NOT_FOUND));
    requireProject(run.getProjectId(), Permission.RUN_VIEW, JOB_NOT_FOUND);
    return job;
  }

  /**
   * Checks the permission on a project. A project of another org answers with {@code notFound}, the
   * same detail a missing row gets, so the two cannot be told apart. A role that lacks the
   * permission still gets FORBIDDEN.
   */
  private void requireProject(String projectId, Permission permission, String notFound) {
    try {
      access.require(projectId, permission);
    } catch (AppException e) {
      if (e.code() == ErrorCode.NOT_FOUND) {
        throw new AppException(ErrorCode.NOT_FOUND, notFound);
      }
      throw e;
    }
  }

  /**
   * The targets to publish: every enabled one when {@code targetIds} is null, else the listed ones.
   * The list is checked whole, so one bad id refuses the request with nothing written. Returns the
   * targets in the order they were read, which is id order.
   */
  private static List<ProjectPublishTarget> chosenTargets(
      List<ProjectPublishTarget> enabled, @Nullable List<String> targetIds) {
    if (targetIds == null) {
      return enabled;
    }
    if (targetIds.isEmpty()) {
      throw new AppException(ErrorCode.VALIDATION_FAILED, "targetIds must not be empty");
    }
    Set<String> enabledIds = new HashSet<>();
    enabled.forEach(target -> enabledIds.add(target.getId()));
    for (String id : targetIds) {
      if (!enabledIds.contains(id)) {
        throw new AppException(
            ErrorCode.VALIDATION_FAILED,
            "targetIds must name enabled targets of the version's spec source");
      }
    }
    Set<String> wanted = new HashSet<>(targetIds);
    return enabled.stream().filter(target -> wanted.contains(target.getId())).toList();
  }

  private ProjectPublishTarget targetOf(PublishJobRecord job) {
    return targets
        .findById(job.getTargetId())
        .orElseThrow(
            () -> new IllegalStateException("publish job " + job.getId() + " has no target"));
  }

  private static PublishJobResponse toResponse(PublishJobRecord job, ProjectPublishTarget target) {
    return new PublishJobResponse(
        job.getId(),
        job.getRunId(),
        job.getTargetId(),
        target.getGenerator(),
        target.getGenerator().registry(),
        job.getStatus(),
        job.getRegistryUrl(),
        job.getCreatedAt(),
        job.getFinishedAt());
  }

  /**
   * Locks the run row until the transaction ends. Every queueing path starts here. A missing run
   * answers {@code notFound}, which names whatever the caller was asked for.
   */
  private GenerationRun lockRun(String runId, String notFound) {
    return runs.findByIdForUpdate(runId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, notFound));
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

  /** Inserts a QUEUED job. The flush makes a constraint failure surface here. */
  private PublishJobRecord insertQueued(String runId, String targetId) {
    PublishJobRecord job = new PublishJobRecord(null, runId, targetId);
    jobs.saveAndFlush(job);
    return job;
  }
}
