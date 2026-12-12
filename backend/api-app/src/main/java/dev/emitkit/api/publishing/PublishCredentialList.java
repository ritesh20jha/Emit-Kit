package dev.emitkit.api.publishing;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.util.List;

/** The body of a list of publish credentials: {@code {"credentials": [...]}}. */
public record PublishCredentialList(
    @Schema(requiredMode = RequiredMode.REQUIRED) List<PublishCredentialResponse> credentials) {}
