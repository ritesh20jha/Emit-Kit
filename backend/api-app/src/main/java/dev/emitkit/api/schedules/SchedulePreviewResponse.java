package dev.emitkit.api.schedules;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/** The next five fire times of a cron expression, in UTC. */
public record SchedulePreviewResponse(@Schema(requiredMode = REQUIRED) List<Instant> fireTimes) {}
