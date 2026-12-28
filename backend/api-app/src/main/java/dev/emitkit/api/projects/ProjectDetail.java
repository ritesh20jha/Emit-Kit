package dev.emitkit.api.projects;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.PrPreviews;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One project in full. {@code outputRepoFullName} is null unless the output goes to a separate
 * repository. {@code prPreviews} is returned whatever the {@code PR_PREVIEWS} flag says. {@code
 * emailMuted} is true when the signed-in user has muted the project's email notifications; it is
 * false for an API token, which has no user.
 */
public record ProjectDetail(
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(requiredMode = REQUIRED) String orgId,
    @Schema(requiredMode = REQUIRED) String repoFullName,
    @Schema(requiredMode = REQUIRED) String specPath,
    @Schema(requiredMode = REQUIRED) String defaultBranch,
    @Schema(requiredMode = REQUIRED) OutputMode outputMode,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String outputRepoFullName,
    @Schema(requiredMode = REQUIRED) WebhookStatus webhook,
    @Schema(requiredMode = REQUIRED) PrPreviews prPreviews,
    @Schema(requiredMode = REQUIRED) Instant createdAt,
    @Schema(requiredMode = REQUIRED) boolean emailMuted) {}
