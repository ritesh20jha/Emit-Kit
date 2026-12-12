package dev.emitkit.api.analytics;

import java.time.LocalDate;
import java.util.Map;

/**
 * One project's (or, when not grouped by project, one org's) non-dry runs on one UTC day. The
 * percentiles are null when no run of the day has finished.
 *
 * @param projectId the project, or null when the aggregate is not grouped by project
 * @param statusCounts run status name to count
 * @param p50Ms median duration of the finished runs in ms
 * @param p95Ms 95th percentile duration of the finished runs in ms
 * @param stepP95 step name to the 95th percentile of its successful, finished durations in ms
 * @param breakingCount runs with change type MAJOR, whatever their status
 * @param versionsReleased successful runs that released an SDK version
 */
record DailyAggregate(
    String projectId,
    LocalDate day,
    Map<String, Integer> statusCounts,
    Long p50Ms,
    Long p95Ms,
    Map<String, Long> stepP95,
    int breakingCount,
    int versionsReleased) {}
