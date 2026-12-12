package dev.emitkit.api.analytics;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;

/** A failure code and how many of the range's failed runs carried it. */
public record TopFailureCode(
    @Schema(requiredMode = REQUIRED) String code, @Schema(requiredMode = REQUIRED) int count) {}
