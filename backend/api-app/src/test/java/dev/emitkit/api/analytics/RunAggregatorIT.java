package dev.emitkit.api.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunDailyStat;
import dev.emitkit.domain.RunDailyStatKey;
import dev.emitkit.domain.RunDailyStatRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * ANL-02 (task 1): the daily rollup of generation runs. Runs against Postgres and Redis. Each test
 * inserts its own runs and clears every table it touches before and after.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class})
class RunAggregatorIT {

  private static final LocalDate DAY_26 = LocalDate.of(2026, 11, 26);
  private static final LocalDate DAY_27 = LocalDate.of(2026, 11, 27);
  private static final LocalDate DAY_28 = LocalDate.of(2026, 11, 28);
  private static final Instant NOON_26 = Instant.parse("2026-11-26T12:00:00Z");
  private static final Instant NOON_27 = Instant.parse("2026-11-27T12:00:00Z");

  @Autowired private AnalyticsRollupService rollup;
  @Autowired private RunAggregator aggregator;
  @Autowired private RunDailyStatRepository stats;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private ProjectRepository projects;
  @Autowired private JdbcClient jdbc;

  private Organization org;
  private Project p;
  private Project q;

  @BeforeEach
  void setUp() {
    clearTables();
    User user =
        users.save(new User(null, 2L, "admin", null, null, "https://avatars.example.com/2"));
    org = organizations.save(new Organization(null, null, "vcs-acme", "acme", "acme", false, null));
    p = newProject(user, "acme/api");
    q = newProject(user, "acme/web");
    insertConfig(p.getId());
    insertConfig(q.getId());
  }

  @AfterEach
  void tearDown() {
    clearTables();
  }

  @Test
  void rollupUpsertIsIdempotent() {
    insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(10));
    insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(20));
    insertRun(p.getId(), "FAILED", NOON_27, NOON_27, NOON_27.plusSeconds(30));

    rollup.rollupDay(DAY_27);
    rollup.rollupDay(DAY_27);

    assertThat(stats.count()).isEqualTo(1);
    RunDailyStat row = statFor(p.getId(), DAY_27);
    assertThat(row.getStatusCounts()).isEqualTo(Map.of("SUCCESS", 2, "FAILED", 1));
  }

  @Test
  void dryRunsAndOtherDaysAreExcluded() {
    String dry = insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(10));
    set(dry, "dry_run", true);
    insertRun(p.getId(), "SUCCESS", NOON_26, NOON_26, NOON_26.plusSeconds(10));

    rollup.rollupRange(DAY_26, DAY_27);

    assertThat(stats.findById(key(p.getId(), DAY_27))).isEmpty();
    assertThat(statFor(p.getId(), DAY_26).getStatusCounts()).isEqualTo(Map.of("SUCCESS", 1));
  }

  @Test
  void unfinishedRunsAreCountedButHaveNoDuration() {
    insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(10));
    insertRun(p.getId(), "RUNNING", NOON_27, NOON_27, null);

    rollup.rollupDay(DAY_27);

    RunDailyStat row = statFor(p.getId(), DAY_27);
    assertThat(row.getStatusCounts()).isEqualTo(Map.of("SUCCESS", 1, "RUNNING", 1));
    assertThat(row.getP50Ms()).isEqualTo(10_000L);
    assertThat(row.getP95Ms()).isEqualTo(10_000L);
  }

  @Test
  void noFinishedRuns_percentilesAreNull() {
    insertRun(p.getId(), "RUNNING", NOON_27, NOON_27, null);

    rollup.rollupDay(DAY_27);

    RunDailyStat row = statFor(p.getId(), DAY_27);
    assertThat(row.getStatusCounts()).isEqualTo(Map.of("RUNNING", 1));
    assertThat(row.getP50Ms()).isNull();
    assertThat(row.getP95Ms()).isNull();
  }

  @Test
  void rerunAfterMoreRunsFinish_updatesTheSameRow() {
    String id = insertRun(p.getId(), "RUNNING", NOON_27, NOON_27, null);
    rollup.rollupDay(DAY_27);
    RunDailyStat first = statFor(p.getId(), DAY_27);

    set(id, "status", "SUCCESS");
    set(id, "finished_at", Timestamp.from(NOON_27.plusSeconds(10)));
    rollup.rollupDay(DAY_27);

    assertThat(stats.count()).isEqualTo(1);
    RunDailyStat second = statFor(p.getId(), DAY_27);
    assertThat(second.getStatusCounts()).isEqualTo(Map.of("SUCCESS", 1));
    assertThat(second.getP50Ms()).isEqualTo(10_000L);
    assertThat(second.getComputedAt()).isAfter(first.getComputedAt());
  }

  @Test
  void orgWidePercentilesAreComputedFromRawRuns() {
    // Project p has durations 10s, 10s, 10s; project q has 30s. Over the raw runs the org p50 is
    // 10s and p95 is 27s. Averaging the per-project figures would give p50 20s and p95 20s.
    insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(10));
    insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(10));
    insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(10));
    insertRun(q.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(30));

    List<DailyAggregate> rows =
        aggregator.aggregate(org.getId(), null, dayStart(DAY_27), dayStart(DAY_28), false);

    assertThat(rows).hasSize(1);
    DailyAggregate org27 = rows.get(0);
    assertThat(org27.projectId()).isNull();
    assertThat(org27.p50Ms()).isEqualTo(10_000L);
    assertThat(org27.p95Ms()).isEqualTo(27_000L);
  }

  @Test
  void durationPercentilesFromFinishedRuns() {
    for (long seconds : List.of(10L, 20L, 30L, 40L, 100L)) {
      insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(seconds));
    }

    rollup.rollupDay(DAY_27);

    RunDailyStat row = statFor(p.getId(), DAY_27);
    assertThat(row.getP50Ms()).isEqualTo(30_000L);
    assertThat(row.getP95Ms()).isEqualTo(88_000L);
  }

  @Test
  void stepP95_groupedByStep() {
    String run1 = insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(60));
    insertStep(run1, "FETCH_SPEC", "SUCCESS", NOON_27, NOON_27.plusMillis(1000));
    insertStep(run1, "PARSE_SPEC", "SUCCESS", NOON_27, NOON_27.plusMillis(500));
    String run2 = insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(60));
    insertStep(run2, "FETCH_SPEC", "SUCCESS", NOON_27, NOON_27.plusMillis(3000));
    // A skipped step is written as 0 ms and must not drag the p95 down (controller ruling R2).
    String run3 = insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(60));
    insertStep(run3, "FETCH_SPEC", "SKIPPED", NOON_27, NOON_27);
    // A step still RUNNING has no finish time and is left out as well.
    String run4 = insertRun(p.getId(), "RUNNING", NOON_27, NOON_27, null);
    insertStep(run4, "FETCH_SPEC", "RUNNING", NOON_27, null);

    rollup.rollupDay(DAY_27);

    assertThat(statFor(p.getId(), DAY_27).getStepP95())
        .isEqualTo(Map.of("FETCH_SPEC", 2_900L, "PARSE_SPEC", 500L));
  }

  @Test
  void breakingCountAndVersionsReleased() {
    String major = insertRun(p.getId(), "FAILED", NOON_27, NOON_27, NOON_27.plusSeconds(10));
    set(major, "change_type", "MAJOR");
    // A failed run can carry a version it never released: it must not count as released.
    set(major, "sdk_version", "1.1.0");
    String released = insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(10));
    set(released, "sdk_version", "1.2.0");
    insertRun(p.getId(), "SUCCESS", NOON_27, NOON_27, NOON_27.plusSeconds(10));

    rollup.rollupDay(DAY_27);

    RunDailyStat row = statFor(p.getId(), DAY_27);
    assertThat(row.getBreakingCount()).isEqualTo(1);
    assertThat(row.getVersionsReleased()).isEqualTo(1);
  }

  @Test
  void dayBoundaryIsUtc() {
    insertRun(
        p.getId(),
        "SUCCESS",
        Instant.parse("2026-11-27T23:59:59Z"),
        Instant.parse("2026-11-27T23:59:59Z"),
        null);
    insertRun(
        p.getId(),
        "SUCCESS",
        Instant.parse("2026-11-28T00:00:00Z"),
        Instant.parse("2026-11-28T00:00:00Z"),
        null);

    rollup.rollupRange(DAY_27, DAY_28);

    assertThat(statFor(p.getId(), DAY_27).getStatusCounts()).isEqualTo(Map.of("SUCCESS", 1));
    assertThat(statFor(p.getId(), DAY_28).getStatusCounts()).isEqualTo(Map.of("SUCCESS", 1));
  }

  @Test
  void rollupRecomputesExactly_staleRowForDayWithNoRunsIsDropped() {
    insertStat(p.getId(), DAY_27, "{\"SUCCESS\": 5}");

    rollup.rollupDay(DAY_27);

    assertThat(stats.findById(key(p.getId(), DAY_27))).isEmpty();
  }

  private RunDailyStat statFor(String projectId, LocalDate day) {
    return stats.findById(key(projectId, day)).orElseThrow();
  }

  private static RunDailyStatKey key(String projectId, LocalDate day) {
    return new RunDailyStatKey(projectId, day);
  }

  private static Instant dayStart(LocalDate day) {
    return day.atStartOfDay().toInstant(ZoneOffset.UTC);
  }

  private Project newProject(User user, String repo) {
    return projects.save(
        new Project(
            null, org.getId(), repo, "openapi.yaml", "main", OutputMode.APPEND, user.getId()));
  }

  private void insertConfig(String projectId) {
    jdbc.sql(
            "insert into project_configs (id, project_id, version, version_strategy, created_by,"
                + " created_at) values (:id, :project, 1, 'EMITKIT_MANAGED',"
                + " (select created_by from projects where id = :project), now())")
        .param("id", Ids.newUlid())
        .param("project", projectId)
        .update();
  }

  private String insertRun(
      String projectId, String status, Instant createdAt, Instant startedAt, Instant finishedAt) {
    String id = Ids.newUlid();
    jdbc.sql(
            "insert into generation_runs (id, project_id, config_id, trigger, status, created_at,"
                + " started_at, finished_at)"
                + " values (:id, :project, (select id from project_configs where project_id ="
                + " :project limit 1), 'MANUAL', :status, :created, :started, :finished)")
        .param("id", id)
        .param("project", projectId)
        .param("status", status)
        .param("created", Timestamp.from(createdAt))
        .param("started", startedAt == null ? null : Timestamp.from(startedAt))
        .param("finished", finishedAt == null ? null : Timestamp.from(finishedAt))
        .update();
    return id;
  }

  private void insertStep(
      String runId, String step, String status, Instant startedAt, Instant finishedAt) {
    jdbc.sql(
            "insert into generation_run_steps (run_id, step, status, started_at, finished_at)"
                + " values (:run, :step, :status, :started, :finished)")
        .param("run", runId)
        .param("step", step)
        .param("status", status)
        .param("started", Timestamp.from(startedAt))
        .param("finished", finishedAt == null ? null : Timestamp.from(finishedAt))
        .update();
  }

  /** A stored rollup row with no runs behind it, as a previous rollup might have left it. */
  private void insertStat(String projectId, LocalDate day, String statusCounts) {
    jdbc.sql(
            "insert into run_daily_stats (org_id, project_id, day, status_counts, computed_at)"
                + " values (:org, :project, :day, cast(:counts as jsonb), now())")
        .param("org", org.getId())
        .param("project", projectId)
        .param("day", day)
        .param("counts", statusCounts)
        .update();
  }

  /** Sets one column of a run. The column names are literals in this test class. */
  private void set(String runId, String column, Object value) {
    jdbc.sql("update generation_runs set " + column + " = :value where id = :id")
        .param("value", value)
        .param("id", runId)
        .update();
  }

  private void clearTables() {
    for (String table :
        List.of(
            "run_daily_stats",
            "run_schedules",
            "generation_run_steps",
            "run_approvals",
            "run_artifacts",
            "lint_results",
            "generation_run_logs",
            "sdk_versions",
            "generation_runs",
            "spec_snapshots",
            "project_configs",
            "projects",
            "org_members",
            "organizations",
            "oauth_accounts",
            "users")) {
      jdbc.sql("delete from " + table).update();
    }
  }
}
