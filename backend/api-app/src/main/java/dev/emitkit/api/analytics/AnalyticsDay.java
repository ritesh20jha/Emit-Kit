package dev.emitkit.api.analytics;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.RunStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * One UTC day of the analytics. {@code successRate} is SUCCESS over SUCCESS, FAILED and CANCELLED
 * and is null when none of those ran; the durations are null when no run of the day has finished.
 *
 * @param runs the sum of {@code statusCounts}, dry runs excluded
 * @param statusCounts run status name to count, only the statuses that occurred
 * @param stepP95Ms step name to its 95th percentile duration in ms
 */
public record AnalyticsDay(
    @Schema(requiredMode = REQUIRED) LocalDate day,
    @Schema(requiredMode = REQUIRED) int runs,
    @Schema(requiredMode = REQUIRED) Map<String, Integer> statusCounts,
    @Schema(
            requiredMode = REQUIRED,
            types = {"number", "null"})
        @Nullable Double successRate,
    @Schema(
            requiredMode = REQUIRED,
            types = {"integer", "null"})
        @Nullable Long p50Ms,
    @Schema(
            requiredMode = REQUIRED,
            types = {"integer", "null"})
        @Nullable Long p95Ms,
    @Schema(requiredMode = REQUIRED) Map<String, Long> stepP95Ms,
    @Schema(requiredMode = REQUIRED) int breakingCount,
    @Schema(requiredMode = REQUIRED) int versionsReleased) {

  /** The day's figures, or zeros and nulls when {@code figures} is null (no runs that day). */
  static AnalyticsDay of(LocalDate day, @Nullable DailyAggregate figures) {
    if (figures == null) {
      return new AnalyticsDay(day, 0, Map.of(), null, null, null, Map.of(), 0, 0);
    }
    Map<String, Integer> counts = new TreeMap<>();
    figures
        .statusCounts()
        .forEach((status, n) -> {
          if (n > 0) {
            counts.put(status, n);
          }
        });
    int runs = counts.values().stream().mapToInt(Integer::intValue).sum();
    int success = counts.getOrDefault(RunStatus.SUCCESS.name(), 0);
    int finished =
        success
            + counts.getOrDefault(RunStatus.FAILED.name(), 0)
            + counts.getOrDefault(RunStatus.CANCELLED.name(), 0);
    Double successRate = finished == 0 ? null : (double) success / finished;
    return new AnalyticsDay(
        day,
        runs,
        counts,
        successRate,
        figures.p50Ms(),
        figures.p95Ms(),
        figures.stepP95(),
        figures.breakingCount(),
        figures.versionsReleased());
  }
}
