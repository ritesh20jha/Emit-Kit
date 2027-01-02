package dev.emitkit.api.publishing;

import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import org.jspecify.annotations.Nullable;

/**
 * The newest publish job of one registry for a version.
 *
 * @param registry the registry the job publishes to
 * @param status where the job is in its life
 * @param jobId the job's ULID, for reading its log
 * @param registryUrl the published package's URL, once the job has succeeded
 */
public record PublishStatusResponse(
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishRegistry registry,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishJobStatus status,
    @Schema(requiredMode = RequiredMode.REQUIRED) String jobId,
    @Schema(types = {"string", "null"}) @Nullable String registryUrl) {}
