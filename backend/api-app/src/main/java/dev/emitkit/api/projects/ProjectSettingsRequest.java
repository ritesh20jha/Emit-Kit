package dev.emitkit.api.projects;

import dev.emitkit.domain.PrPreviews;
import jakarta.validation.constraints.NotNull;

/** The project settings a caller can change. A missing or unknown value is a validation error. */
public record ProjectSettingsRequest(@NotNull PrPreviews prPreviews) {}
