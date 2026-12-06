package dev.emitkit.common.events;

import java.time.Instant;

/**
 * A generation run is waiting for a person to approve breaking changes.
 *
 * @param id the event id
 * @param orgId the owning organization
 * @param occurredAt when the approval was requested
 * @param runId the generation run waiting for approval
 * @param projectId the project the run belongs to
 * @param repoFullName the repository the run targets
 * @param breakingChangeCount the number of breaking changes awaiting approval
 */
public record ApprovalRequested(
    String id,
    String orgId,
    Instant occurredAt,
    String runId,
    String projectId,
    String repoFullName,
    int breakingChangeCount)
    implements DomainEvent {}
