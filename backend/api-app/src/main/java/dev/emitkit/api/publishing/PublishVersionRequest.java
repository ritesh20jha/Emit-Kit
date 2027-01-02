package dev.emitkit.api.publishing;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The body of a manual publish. Without {@code targetIds}, every enabled target of the version's
 * spec source is published, in either mode.
 *
 * @param targetIds the targets to publish, or null for all enabled targets of the source
 */
public record PublishVersionRequest(
    @Schema(types = {"array", "null"}) @Nullable List<String> targetIds) {}
