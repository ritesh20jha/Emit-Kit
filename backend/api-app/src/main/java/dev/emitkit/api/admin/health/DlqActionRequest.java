package dev.emitkit.api.admin.health;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * The dead-lettered message an operator acts on.
 *
 * @param messageId the id the list showed for the message
 */
public record DlqActionRequest(
    @Schema(requiredMode = REQUIRED) @NotBlank @Size(max = 255) String messageId) {}
