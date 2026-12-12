package dev.emitkit.api.analytics;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunDailyStat;
import dev.emitkit.domain.RunDailyStatRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Builds the analytics report. Days before yesterday (UTC) come from {@code run_daily_stats}.
 * Yesterday and today are computed live with the same {@link RunAggregator} query as the rollup,
 * because the nightly job may be late or have failed. Every day of the range is present,
 * zero-filled.
 */
@Service
public class AnalyticsService {

  /** The most days one request may cover: a leap year fits, 367 days does not. */
  static final int MAX_DAYS = 366;

  static final int MAX_FAILURE_CODES = 10;

  private final RunAggregator aggregator;
  private final RunDailyStatRepository stats;
  private final ProjectRepository projects;
  private final Clock clock;

  public AnalyticsService(
      RunAggregator aggregator,
      RunDailyStatRepository stats,
      ProjectRepository projects,
      Clock clock) {
    this.aggregator = aggregator;
    this.stats = stats;
    this.projects = projects;
    this.clock = clock;
  }

  /**
   * The report for {@code orgId}, or for {@code projectId} when it is given.
   *
   * @param projectId a project of {@code orgId}, or null for the whole organization
   * @throws AppException VALIDATION_FAILED when {@code from} is after {@code to} or the range
   *     covers more than 366 days; NOT_FOUND when {@code projectId} is not a live project of the
   *     org
   */
  public AnalyticsResponse report(
      String orgId, @Nullable String projectId, LocalDate from, LocalDate to) {
    validateRange(from, to);
    if (projectId != null) {
      projects
          .findById(projectId)
          .filter(p -> orgId.equals(p.getOrgId()))
          .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "project not found"));
    }
    LocalDate yesterday = LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(1);
    Map<LocalDate, DailyAggregate> figures =
        projectId == null
            ? orgFigures(orgId, from, to, yesterday)
            : projectFigures(projectId, from, to, yesterday);
    List<AnalyticsDay> days =
        from.datesUntil(to.plusDays(1)).map(day -> AnalyticsDay.of(day, figures.get(day))).toList();
    List<TopFailureCode> topFailureCodes =
        aggregator.topFailureCodes(
            projectId == null ? orgId : null,
            projectId,
            startOf(from),
            startOf(to.plusDays(1)),
            MAX_FAILURE_CODES);
    return new AnalyticsResponse(from, to, projectId, days, topFailureCodes);
  }

  /**
   * Org-wide: a stored day's counts are summed across the org's rows. Percentiles cannot be merged
   * from per-project rows, so they come from one live query over the whole range.
   */
  private Map<LocalDate, DailyAggregate> orgFigures(
      String orgId, LocalDate from, LocalDate to, LocalDate yesterday) {
    Map<LocalDate, DailyAggregate> live = byDay(liveAggregates(orgId, null, from, to));
    Map<LocalDate, DailyAggregate> figures = new HashMap<>();
    LocalDate storedTo = storedTo(to, yesterday);
    if (!from.isAfter(storedTo)) {
      stats.findByOrgIdAndKeyDayBetween(orgId, from, storedTo).stream()
          .collect(Collectors.groupingBy(row -> row.getKey().getDay()))
          .forEach((day, rows) -> figures.put(day, summed(day, rows, live.get(day))));
    }
    for (DailyAggregate f : live.values()) {
      if (!f.day().isBefore(yesterday)) {
        figures.put(f.day(), f);
      }
    }
    return figures;
  }

  /**
   * Project-scoped: stored days exactly as the rollup wrote them, then live yesterday and today.
   */
  private Map<LocalDate, DailyAggregate> projectFigures(
      String projectId, LocalDate from, LocalDate to, LocalDate yesterday) {
    Map<LocalDate, DailyAggregate> figures = new HashMap<>();
    LocalDate storedTo = storedTo(to, yesterday);
    if (!from.isAfter(storedTo)) {
      for (RunDailyStat row :
          stats.findByKeyProjectIdInAndKeyDayBetween(List.of(projectId), from, storedTo)) {
        LocalDate day = row.getKey().getDay();
        figures.put(
            day,
            new DailyAggregate(
                projectId,
                day,
                row.getStatusCounts(),
                row.getP50Ms(),
                row.getP95Ms(),
                row.getStepP95(),
                row.getBreakingCount(),
                row.getVersionsReleased()));
      }
    }
    LocalDate liveFrom = from.isAfter(yesterday) ? from : yesterday;
    if (!liveFrom.isAfter(to)) {
      for (DailyAggregate live : liveAggregates(null, projectId, liveFrom, to)) {
        figures.put(live.day(), live);
      }
    }
    return figures;
  }

  /** A stored day across the org's projects: counts and releases summed, percentiles live. */
  private static DailyAggregate summed(
      LocalDate day, List<RunDailyStat> rows, @Nullable DailyAggregate live) {
    Map<String, Integer> counts = new TreeMap<>();
    int breaking = 0;
    int released = 0;
    for (RunDailyStat row : rows) {
      row.getStatusCounts().forEach((status, n) -> counts.merge(status, n, Integer::sum));
      breaking += row.getBreakingCount();
      released += row.getVersionsReleased();
    }
    return new DailyAggregate(
        null,
        day,
        counts,
        live == null ? null : live.p50Ms(),
        live == null ? null : live.p95Ms(),
        live == null ? Map.of() : live.stepP95(),
        breaking,
        released);
  }

  /** The last day read from the rollup: the day before yesterday, or {@code to} if earlier. */
  private static LocalDate storedTo(LocalDate to, LocalDate yesterday) {
    return to.isBefore(yesterday) ? to : yesterday.minusDays(1);
  }

  /** Live aggregates for {@code [from, to]}, one per day that has runs. */
  private List<DailyAggregate> liveAggregates(
      @Nullable String orgId, @Nullable String projectId, LocalDate from, LocalDate to) {
    return aggregator.aggregate(orgId, projectId, startOf(from), startOf(to.plusDays(1)), false);
  }

  private static Map<LocalDate, DailyAggregate> byDay(List<DailyAggregate> aggregates) {
    return aggregates.stream().collect(Collectors.toMap(DailyAggregate::day, Function.identity()));
  }

  /**
   * @throws AppException VALIDATION_FAILED when {@code from} is after {@code to} or the inclusive
   *     range covers more than {@link #MAX_DAYS} days
   */
  static void validateRange(LocalDate from, LocalDate to) {
    if (from.isAfter(to)) {
      throw new AppException(ErrorCode.VALIDATION_FAILED, "from must not be later than to");
    }
    if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
      throw new AppException(
          ErrorCode.VALIDATION_FAILED, "the range may cover at most " + MAX_DAYS + " days");
    }
  }

  private static Instant startOf(LocalDate day) {
    return day.atStartOfDay().toInstant(ZoneOffset.UTC);
  }
}
