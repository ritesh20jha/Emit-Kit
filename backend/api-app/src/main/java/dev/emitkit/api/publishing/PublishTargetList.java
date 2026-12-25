package dev.emitkit.api.publishing;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.util.List;

/**
 * The body of a project's publish targets: {@code {"targets": [...]}}, by spec source, then
 * generator.
 */
public record PublishTargetList(
    @Schema(requiredMode = RequiredMode.REQUIRED) List<PublishTargetResponse> targets) {}
