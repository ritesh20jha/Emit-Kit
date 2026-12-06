package dev.emitkit.api.runs;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/**
 * Starts a run. A dry run generates and checks the output without committing it.
 *
 * @param dryRun whether to generate and check the output without committing it
 * @param specSourceId the id (a ULID, not the slug) of the spec source to run; absent or blank for
 *     the project's default source
 */
public record TriggerRunRequest(
    @Schema(requiredMode = REQUIRED) boolean dryRun,
    @Schema(types = {"string", "null"}) @Nullable String specSourceId) {}
