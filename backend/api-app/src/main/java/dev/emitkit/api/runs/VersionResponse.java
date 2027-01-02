package dev.emitkit.api.runs;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.api.publishing.PublishStatusResponse;
import dev.emitkit.domain.ChangeType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A published SDK version of a project and the run that produced it. {@code publishes} holds the
 * newest publish job per registry, and is empty while publishing is off for the organization.
 */
public record VersionResponse(
    @Schema(requiredMode = REQUIRED) String version,
    @Schema(requiredMode = REQUIRED) ChangeType changeType,
    @Schema(requiredMode = REQUIRED) String runId,
    @Schema(requiredMode = REQUIRED) String changelog,
    @Schema(requiredMode = REQUIRED) Instant createdAt,
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(types = {"string", "null"}) @Nullable String specSourceId,
    @Schema(requiredMode = REQUIRED) List<PublishStatusResponse> publishes) {}
