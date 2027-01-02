package dev.emitkit.api.publishing;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.util.List;

/** The jobs a manual publish queued, or found already active, in target order. */
public record PublishJobList(
    @Schema(requiredMode = RequiredMode.REQUIRED) List<PublishJobResponse> jobs) {}
