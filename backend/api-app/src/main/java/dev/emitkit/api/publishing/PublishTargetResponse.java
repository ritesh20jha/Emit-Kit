package dev.emitkit.api.publishing;

import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.PublishRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

/**
 * A publish target as the API returns it.
 *
 * @param id the target's ULID; a re-added target keeps the id it had
 * @param specSourceId the spec source it publishes
 * @param generator the generated language
 * @param registry the registry the generator publishes to
 * @param credentialId the credential it publishes with
 * @param mode when it publishes
 * @param enabled whether it publishes; a removed target with publish jobs stays here, disabled
 */
public record PublishTargetResponse(
    @Schema(requiredMode = RequiredMode.REQUIRED) String id,
    @Schema(requiredMode = RequiredMode.REQUIRED) String specSourceId,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishGenerator generator,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishRegistry registry,
    @Schema(requiredMode = RequiredMode.REQUIRED) String credentialId,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishMode mode,
    @Schema(requiredMode = RequiredMode.REQUIRED) boolean enabled) {}
