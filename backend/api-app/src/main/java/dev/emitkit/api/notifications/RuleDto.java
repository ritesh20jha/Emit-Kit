package dev.emitkit.api.notifications;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.NotificationEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

/**
 * One rule: deliver {@code event} to {@code channelId}, for one project or, when {@code projectId}
 * is null, for every project of the organization.
 *
 * @param event the event the rule matches; required
 * @param projectId the project the rule covers, or null for all projects
 * @param channelId the channel that receives the event; required
 */
public record RuleDto(
    @Schema(requiredMode = REQUIRED) @NotNull NotificationEvent event,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String projectId,
    @Schema(requiredMode = REQUIRED) @NotBlank String channelId) {}
