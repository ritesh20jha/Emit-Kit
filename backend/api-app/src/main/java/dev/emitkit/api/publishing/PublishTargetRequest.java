package dev.emitkit.api.publishing;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.util.List;

/**
 * The body of a replace: the complete set of a project's publish targets. A target of the project
 * that the list leaves out is deleted, or disabled when it has publish jobs.
 *
 * @param targets every target the project should have after the replace; an empty list removes them
 *     all
 */
public record PublishTargetRequest(
    @Schema(requiredMode = RequiredMode.REQUIRED) List<PublishTargetEntry> targets) {}
