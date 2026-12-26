package dev.emitkit.api.admin.health;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The outcome of an action on a dead-lettered message.
 *
 * @param queue the queue the message was taken from
 * @param messageId the id of the message acted on
 * @param action what happened to the message
 */
public record DlqActionResponse(
    @Schema(requiredMode = REQUIRED) String queue,
    @Schema(requiredMode = REQUIRED) String messageId,
    @Schema(requiredMode = REQUIRED) DlqActionOutcome action) {}
