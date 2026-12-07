package dev.emitkit.api.schedules;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/**
 * The body of {@code PUT /api/v1/spec-sources/{sid}/schedule}. The cron is a 5- or 6-field
 * expression and the timezone an IANA zone id. {@code skipIfUnchanged} is optional and defaults to
 * true.
 */
public record ScheduleRequest(
    @NotBlank @Size(max = 126) String cron,
    @NotBlank @Size(max = 64) String timezone,
    @NotNull Boolean enabled,
    @Schema(types = {"boolean", "null"}) @Nullable Boolean skipIfUnchanged) {}
