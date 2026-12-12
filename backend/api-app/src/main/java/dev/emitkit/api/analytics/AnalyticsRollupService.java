package dev.emitkit.api.analytics;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the daily rollup of generation runs into {@code run_daily_stats}. Idempotent: each row is
 * an upsert keyed by project and day, so rolling a day up again rewrites the same values (with a
 * newer {@code computed_at}) rather than adding rows.
 */
@Service
public class AnalyticsRollupService {

  private static final String UPSERT =
      """
      insert into run_daily_stats (org_id, project_id, day, status_counts, p50_ms, p95_ms,
          step_p95, breaking_count, versions_released, computed_at)
      select p.org_id, :projectId, cast(:day as date), cast(:statusCounts as jsonb),
          cast(:p50 as bigint), cast(:p95 as bigint), cast(:stepP95 as jsonb),
          cast(:breaking as int), cast(:released as int), cast(:computedAt as timestamptz)
      from projects p where p.id = :projectId
      on conflict (project_id, day) do update set
          org_id = excluded.org_id,
          status_counts = excluded.status_counts,
          p50_ms = excluded.p50_ms,
          p95_ms = excluded.p95_ms,
          step_p95 = excluded.step_p95,
          breaking_count = excluded.breaking_count,
          versions_released = excluded.versions_released,
          computed_at = excluded.computed_at
      """;

  private final RunAggregator aggregator;
  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Clock clock;

  public AnalyticsRollupService(
      RunAggregator aggregator, JdbcClient jdbc, JsonMapper json, Clock clock) {
    this.aggregator = aggregator;
    this.jdbc = jdbc;
    this.json = json;
    this.clock = clock;
  }

  /** Rolls up one UTC day, for every project. Returns the number of rows written. */
  @Transactional
  public int rollupDay(LocalDate day) {
    return rollupRange(day, day);
  }

  /**
   * Rolls up the UTC days {@code from} to {@code to}, both inclusive, for every project. Returns
   * the number of rows written. Nothing is written when {@code from} is after {@code to}. The
   * stored rows of those days are deleted first, so a day that no longer has runs loses its row.
   */
  @Transactional
  public int rollupRange(LocalDate from, LocalDate to) {
    Instant fromAt = from.atStartOfDay().toInstant(ZoneOffset.UTC);
    Instant toAt = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    Instant computedAt = Instant.now(clock);
    List<DailyAggregate> rows = aggregator.aggregate(null, null, fromAt, toAt, true);
    jdbc.sql("delete from run_daily_stats where day between :from and :to")
        .param("from", from)
        .param("to", to)
        .update();
    for (DailyAggregate row : rows) {
      upsert(row, computedAt);
    }
    return rows.size();
  }

  private void upsert(DailyAggregate row, Instant computedAt) {
    jdbc.sql(UPSERT)
        .param("projectId", row.projectId())
        .param("day", row.day())
        .param("statusCounts", json.writeValueAsString(row.statusCounts()))
        .param("p50", row.p50Ms())
        .param("p95", row.p95Ms())
        .param("stepP95", json.writeValueAsString(row.stepP95()))
        .param("breaking", row.breakingCount())
        .param("released", row.versionsReleased())
        .param("computedAt", Timestamp.from(computedAt))
        .update();
  }
}
