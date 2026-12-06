package dev.emitkit.api.projects;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;

/** How many generation runs and released versions a spec source has. */
public record SpecSourceUsage(
    @Schema(requiredMode = REQUIRED) int runs, @Schema(requiredMode = REQUIRED) int versions) {}
