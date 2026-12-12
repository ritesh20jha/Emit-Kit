package dev.emitkit.api.analytics;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

/**
 * The aggregate SQL shared by the nightly rollup and the live part of the analytics API, so both
 * count the same runs. Only non-dry runs count, by {@code created_at} in UTC.
 */
@Component
class RunAggregator {

  /** The UTC day of a run's creation. */
  private static final String DAY = "(r.created_at at time zone 'UTC')::date";

  /** Non-dry runs created in the window. Bound with {@code :from} (inclusive) and {@code :to}. */
  private static final String RUN_WINDOW =
      " r.dry_run = false and r.created_at >= :from and r.created_at < :to";

  private final JdbcClient jdbc;

  RunAggregator(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Aggregates the runs created in {@code [from, to)}, scoped to a project when {@code projectId}
   * is given, else to an org when {@code orgId} is given, else to every project.
   *
   * @param byProject when false, the result has one row per day with a null {@code projectId}
   */
  List<DailyAggregate> aggregate(
      @Nullable String orgId,
      @Nullable String projectId,
      Instant from,
      Instant to,
      boolean byProject) {
    Map<String, Object> params = new HashMap<>();
    params.put("from", Timestamp.from(from));
    params.put("to", Timestamp.from(to));
    String window = RUN_WINDOW + scope(orgId, projectId, params);
    String key = byProject ? "r.project_id" : "cast(null as varchar)";

    Map<Key, Map<String, Integer>> statusCounts = new LinkedHashMap<>();
    for (Counted c :
        query(
            "select "
                + key
                + " as project_id, "
                + DAY
                + " as day, r.status as status, count(*) as n from generation_runs r where"
                + window
                + " group by 1, 2, 3",
            params,
            (rs, row) ->
                new Counted(
                    rs.getString("project_id"),
                    rs.getObject("day", LocalDate.class),
                    rs.getString("status"),
                    rs.getInt("n")))) {
      statusCounts
          .computeIfAbsent(new Key(c.projectId(), c.day()), k -> new TreeMap<>())
          .put(c.status(), c.count());
    }

    Map<Key, Percentiles> durations = new HashMap<>();
    for (Percentiles p :
        query(
            "select "
                + key
                + " as project_id, "
                + DAY
                + " as day,"
                + " round(percentile_cont(0.5) within group (order by"
                + " extract(epoch from (r.finished_at - r.started_at)) * 1000)::float8)::bigint as p50,"
                + " round(percentile_cont(0.95) within group (order by"
                + " extract(epoch from (r.finished_at - r.started_at)) * 1000)::float8)::bigint as p95"
                + " from generation_runs r where"
                + window
                + " and r.started_at is not null and r.finished_at is not null"
                + " group by 1, 2",
            params,
            (rs, row) ->
                new Percentiles(
                    rs.getString("project_id"),
                    rs.getObject("day", LocalDate.class),
                    (Long) rs.getObject("p50"),
                    (Long) rs.getObject("p95")))) {
      durations.put(new Key(p.projectId(), p.day()), p);
    }

    Map<Key, Map<String, Long>> stepP95 = new HashMap<>();
    for (StepPercentile s :
        query(
            "select "
                + key
                + " as project_id, "
                + DAY
                + " as day, s.step as step,"
                + " round(percentile_cont(0.95) within group (order by"
                + " extract(epoch from (s.finished_at - s.started_at)) * 1000)::float8)::bigint as p95"
                + " from generation_run_steps s join generation_runs r on r.id = s.run_id where"
                + window
                + " and s.status = 'SUCCESS' and s.finished_at is not null"
                + " group by 1, 2, 3",
            params,
            (rs, row) ->
                new StepPercentile(
                    rs.getString("project_id"),
                    rs.getObject("day", LocalDate.class),
                    rs.getString("step"),
                    (Long) rs.getObject("p95")))) {
      stepP95
          .computeIfAbsent(new Key(s.projectId(), s.day()), k -> new TreeMap<>())
          .put(s.step(), s.p95());
    }

    Map<Key, Releases> releases = new HashMap<>();
    for (Releases r :
        query(
            "select "
                + key
                + " as project_id, "
                + DAY
                + " as day,"
                + " count(*) filter (where r.change_type = 'MAJOR') as breaking,"
                + " count(*) filter (where r.status = 'SUCCESS' and r.sdk_version is not null)"
                + " as released"
                + " from generation_runs r where"
                + window
                + " group by 1, 2",
            params,
            (rs, row) ->
                new Releases(
                    rs.getString("project_id"),
                    rs.getObject("day", LocalDate.class),
                    rs.getInt("breaking"),
                    rs.getInt("released")))) {
      releases.put(new Key(r.projectId(), r.day()), r);
    }

    return statusCounts.entrySet().stream()
        .map(e -> {
          Key k = e.getKey();
          Percentiles d = durations.get(k);
          Releases r = releases.get(k);
          return new DailyAggregate(
              k.projectId(),
              k.day(),
              e.getValue(),
              d == null ? null : d.p50(),
              d == null ? null : d.p95(),
              stepP95.getOrDefault(k, Map.of()),
              r == null ? 0 : r.breaking(),
              r == null ? 0 : r.released());
        })
        .toList();
  }

  /**
   * The most frequent failure codes of the FAILED non-dry runs created in {@code [from, to)}, most
   * frequent first, ties broken by code. Scoped like {@link #aggregate}.
   */
  List<TopFailureCode> topFailureCodes(
      @Nullable String orgId, @Nullable String projectId, Instant from, Instant to, int limit) {
    Map<String, Object> params = new HashMap<>();
    params.put("from", Timestamp.from(from));
    params.put("to", Timestamp.from(to));
    params.put("limit", limit);
    String window = RUN_WINDOW + scope(orgId, projectId, params);
    return query(
        "select r.failure_code as code, count(*) as n from generation_runs r where"
            + window
            + " and r.status = 'FAILED' and r.failure_code is not null"
            + " group by r.failure_code order by n desc, r.failure_code limit :limit",
        params,
        (rs, row) -> new TopFailureCode(rs.getString("code"), rs.getInt("n")));
  }

  /** The SQL that scopes runs to a project, else to an org, else to every project. */
  private static String scope(
      @Nullable String orgId, @Nullable String projectId, Map<String, Object> params) {
    if (projectId != null) {
      params.put("projectId", projectId);
      return " and r.project_id = :projectId";
    }
    if (orgId != null) {
      params.put("orgId", orgId);
      return " and r.project_id in (select p.id from projects p where p.org_id = :orgId)";
    }
    return "";
  }

  private <T> List<T> query(String sql, Map<String, Object> params, RowMapper<T> mapper) {
    return jdbc.sql(sql).params(params).query(mapper).list();
  }

  private record Key(String projectId, LocalDate day) {}

  private record Counted(String projectId, LocalDate day, String status, int count) {}

  private record Percentiles(String projectId, LocalDate day, Long p50, Long p95) {}

  private record StepPercentile(String projectId, LocalDate day, String step, Long p95) {}

  private record Releases(String projectId, LocalDate day, int breaking, int released) {}
}
