package dev.emitkit.common.events;

import java.time.Instant;

/**
 * A release tag was created in a repository.
 *
 * @param id the event id
 * @param orgId the owning organization
 * @param occurredAt when the tag was created
 * @param projectId the project the release belongs to
 * @param repoFullName the repository the tag is in
 * @param tag the tag name, for example {@code sdk/v1.2.0}
 * @param commitSha the commit the tag points to
 * @param prNumber the pull request that produced the release
 */
public record ReleaseTagged(
    String id,
    String orgId,
    Instant occurredAt,
    String projectId,
    String repoFullName,
    String tag,
    String commitSha,
    int prNumber)
    implements DomainEvent {}
