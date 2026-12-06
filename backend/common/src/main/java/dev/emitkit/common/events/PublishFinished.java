package dev.emitkit.common.events;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A publish job reached a terminal state for one registry target.
 *
 * @param id the event id
 * @param orgId the owning organization
 * @param occurredAt when the publish job finished
 * @param publishJobId the publish job
 * @param projectId the project being published
 * @param targetId the publish target
 * @param registry {@code NPM}, {@code PYPI} or {@code MAVEN_CENTRAL}
 * @param status {@code SUCCEEDED} or {@code FAILED}
 * @param registryUrl the URL of the published package, or null if it was not published
 * @param failureCode the failure code, or null if the publish succeeded
 */
public record PublishFinished(
    String id,
    String orgId,
    Instant occurredAt,
    String publishJobId,
    String projectId,
    String targetId,
    String registry,
    String status,
    @Nullable String registryUrl,
    @Nullable String failureCode)
    implements DomainEvent {}
