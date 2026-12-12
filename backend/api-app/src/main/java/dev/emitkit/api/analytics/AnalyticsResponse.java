package dev.emitkit.api.analytics;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The analytics of an organization, or of one of its projects, over a date range.
 *
 * @param projectId the project the figures are scoped to, or null for the whole organization
 * @param days one entry per UTC day of the range, in ascending order, zero-filled
 * @param topFailureCodes the most frequent failure codes of the range, most frequent first
 */
public record AnalyticsResponse(
    @Schema(requiredMode = REQUIRED) LocalDate from,
    @Schema(requiredMode = REQUIRED) LocalDate to,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String projectId,
    @Schema(requiredMode = REQUIRED) List<AnalyticsDay> days,
    @Schema(requiredMode = REQUIRED) List<TopFailureCode> topFailureCodes) {}
