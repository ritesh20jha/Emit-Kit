package dev.emitkit.api.publishing;

import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A publish job as the API returns it.
 *
 * @param id the job's ULID
 * @param runId the run whose output it publishes
 * @param targetId the publish target it publishes with
 * @param generator the generated language of the target
 * @param registry the registry the job publishes to
 * @param status where the job is in its life
 * @param registryUrl the published package's URL, once the job has succeeded
 * @param createdAt when the job was queued
 * @param finishedAt when the job ended; null while it is queued or running
 */
public record PublishJobResponse(
    @Schema(requiredMode = RequiredMode.REQUIRED) String id,
    @Schema(requiredMode = RequiredMode.REQUIRED) String runId,
    @Schema(requiredMode = RequiredMode.REQUIRED) String targetId,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishGenerator generator,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishRegistry registry,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishJobStatus status,
    @Schema(types = {"string", "null"}) @Nullable String registryUrl,
    @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
    @Schema(types = {"string", "null"}) @Nullable Instant finishedAt) {}
