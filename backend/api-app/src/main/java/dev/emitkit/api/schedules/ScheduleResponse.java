package dev.emitkit.api.schedules;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A spec source's schedule. The cron is returned as the six fields that were stored. Timestamps are
 * UTC; the timezone only drives the cron.
 *
 * @param lastFiredAt when the schedule last fired, or null when it has not fired yet
 */
public record ScheduleResponse(
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(requiredMode = REQUIRED) String specSourceId,
    @Schema(requiredMode = REQUIRED) String cron,
    @Schema(requiredMode = REQUIRED) String timezone,
    @Schema(requiredMode = REQUIRED) boolean enabled,
    @Schema(requiredMode = REQUIRED) boolean skipIfUnchanged,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable Instant lastFiredAt,
    @Schema(requiredMode = REQUIRED) Instant nextFireAt,
    @Schema(requiredMode = REQUIRED) String createdBy) {}
