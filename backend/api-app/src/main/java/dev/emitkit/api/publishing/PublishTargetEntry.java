package dev.emitkit.api.publishing;

import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishMode;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

/**
 * One target in a replace. Every field is required: {@code enabled} is boxed so that an absent
 * value is reported, not read as {@code false}.
 *
 * @param specSourceId the spec source of the project that this generator is published for
 * @param generator the generated language to publish
 * @param credentialId the org's credential to publish with; its registry must match the generator
 * @param mode when the target publishes
 * @param enabled whether the target publishes at all
 */
public record PublishTargetEntry(
    @Schema(requiredMode = RequiredMode.REQUIRED) String specSourceId,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishGenerator generator,
    @Schema(requiredMode = RequiredMode.REQUIRED) String credentialId,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishMode mode,
    @Schema(requiredMode = RequiredMode.REQUIRED) Boolean enabled) {}
