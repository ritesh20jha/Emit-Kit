package dev.emitkit.domain;

import dev.emitkit.common.events.ApprovalRequested;
import dev.emitkit.common.events.PrOpened;
import dev.emitkit.common.events.ReleaseTagged;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.id.Ids;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Builds the run and release events (NTF-02) and writes them to the outbox. Every method must run
 * inside the transaction that saves the change it describes, because {@link DomainEventPublisher}
 * requires one. The API and worker apps import this class explicitly; it is not component-scanned.
 */
@Component
public class RunEvents {

  private final DomainEventPublisher publisher;
  private final ProjectRepository projects;

  public RunEvents(DomainEventPublisher publisher, ProjectRepository projects) {
    this.publisher = publisher;
    this.projects = projects;
  }

  /**
   * Publishes {@code RunFinished} for a run that has just reached a terminal status. Call it after
   * the status and {@code finishedAt} are set, inside the transaction that saves them. A {@code
   * PR_PREVIEW} run publishes nothing: it ends on every push to its pull request.
   *
   * @param run the run, already in its terminal status
   */
  public void runFinished(GenerationRun run) {
    if (run.getTrigger() == RunTrigger.PR_PREVIEW) {
      return;
    }
    Project project = project(run.getProjectId());
    Long durationMs =
        run.getStartedAt() == null
            ? null
            : Duration.between(run.getStartedAt(), run.getFinishedAt()).toMillis();
    publisher.publish(
        new RunFinished(
            Ids.newUlid(),
            project.getOrgId(),
            Instant.now(),
            run.getId(),
            project.getId(),
            project.getRepoFullName(),
            run.getSpecSourceId(),
            run.getStatus().name(),
            run.getTrigger().name(),
            run.getSdkVersion(),
            durationMs,
            run.getFailureCode()));
  }

  /**
   * Publishes {@code ApprovalRequested} for a run that now waits for approval of its breaking
   * changes.
   *
   * @param run the run awaiting approval
   * @param breakingChanges the number of breaking changes the run found
   */
  public void approvalRequested(GenerationRun run, int breakingChanges) {
    Project project = project(run.getProjectId());
    publisher.publish(
        new ApprovalRequested(
            Ids.newUlid(),
            project.getOrgId(),
            Instant.now(),
            run.getId(),
            project.getId(),
            project.getRepoFullName(),
            breakingChanges));
  }

  /**
   * Publishes {@code PrOpened} for a run that has just gained its pull request.
   *
   * @param run the run that opened the pull request
   * @param prNumber the pull request number the VCS returned
   * @param prUrl the pull request URL the VCS returned
   */
  public void prOpened(GenerationRun run, int prNumber, String prUrl) {
    Project project = project(run.getProjectId());
    publisher.publish(
        new PrOpened(
            Ids.newUlid(),
            project.getOrgId(),
            Instant.now(),
            run.getId(),
            project.getId(),
            project.getRepoFullName(),
            prNumber,
            prUrl));
  }

  /**
   * Publishes {@code ReleaseTagged} for a tag that the VCS has just created.
   *
   * @param project the project that owns the tagged repository
   * @param tag the tag as passed to the VCS, for example {@code sdk/v1.2.0}
   * @param commitSha the merge commit the tag points at
   * @param prNumber the number of the pull request that was merged
   */
  public void releaseTagged(Project project, String tag, String commitSha, int prNumber) {
    publisher.publish(
        new ReleaseTagged(
            Ids.newUlid(),
            project.getOrgId(),
            Instant.now(),
            project.getId(),
            project.getRepoFullName(),
            tag,
            commitSha,
            prNumber));
  }

  /**
   * Loads the project even when it is soft-deleted, because a run of a deleted project still
   * finishes. A missing row is a broken reference, so it fails the transaction rather than dropping
   * the event.
   */
  private Project project(String projectId) {
    return projects
        .findByIdIncludingDeleted(projectId)
        .orElseThrow(() -> new IllegalStateException("project " + projectId + " does not exist"));
  }
}
