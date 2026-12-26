package dev.emitkit.common.events;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A generation run reached a terminal state.
 *
 * @param id the event id
 * @param orgId the owning organization
 * @param occurredAt when the run finished
 * @param runId the generation run
 * @param projectId the project the run belongs to
 * @param repoFullName the repository the run targets, for example {@code acme/petstore-sdk}
 * @param specSourceId the spec source of the run, or null if the run names none
 * @param status {@code SUCCESS}, {@code FAILED} or {@code CANCELLED}
 * @param trigger the run trigger name
 * @param version the generated version, or null if none was produced
 * @param durationMs the run duration in milliseconds, or null if unknown
 * @param failureCode the failure code, or null if the run did not fail
 */
public record RunFinished(
    String id,
    String orgId,
    Instant occurredAt,
    String runId,
    String projectId,
    String repoFullName,
    @Nullable String specSourceId,
    String status,
    String trigger,
    @Nullable String version,
    @Nullable Long durationMs,
    @Nullable String failureCode)
    implements DomainEvent {}
