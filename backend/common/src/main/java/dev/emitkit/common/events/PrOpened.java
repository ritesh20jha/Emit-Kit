package dev.emitkit.common.events;

import java.time.Instant;

/**
 * A pull request was opened for a generation run.
 *
 * @param id the event id
 * @param orgId the owning organization
 * @param occurredAt when the pull request was opened
 * @param runId the generation run that opened the pull request
 * @param projectId the project the run belongs to
 * @param repoFullName the repository the pull request is in
 * @param prNumber the pull request number
 * @param prUrl the pull request URL
 */
public record PrOpened(
    String id,
    String orgId,
    Instant occurredAt,
    String runId,
    String projectId,
    String repoFullName,
    int prNumber,
    String prUrl)
    implements DomainEvent {}
