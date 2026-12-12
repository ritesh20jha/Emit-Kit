package dev.emitkit.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.analytics.AnalyticsRollupService;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunDailyStatKey;
import dev.emitkit.domain.RunDailyStatRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.support.StorageBasedLockProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * ANL-02 (task 2): the nightly rollup job and the backfill runner. The clock is fixed at
 * 2026-11-28T00:15Z, so the job rolls up the 27th and the 26th. Each test inserts its own runs and
 * clears the tables it touches before and after.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class})
class AnalyticsRollupJobIT {

  private static final String LOCK_NAME = "analytics-rollup";
  private static final Instant NOW = Instant.parse("2026-11-28T00:15:00Z");

  /**
   * Primary, so the rollup service uses the fixed clock. The name differs from ScheduleConfig's.
   */
  @TestConfiguration(proxyBeanMethods = false)
  static class FixedClock {
    @Bean
    @Primary
    Clock analyticsTestClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  private static final LocalDate DAY_19 = LocalDate.of(2026, 11, 19);
  private static final LocalDate DAY_20 = LocalDate.of(2026, 11, 20);
  private static final LocalDate DAY_21 = LocalDate.of(2026, 11, 21);
  private static final LocalDate DAY_22 = LocalDate.of(2026, 11, 22);
  private static final LocalDate DAY_23 = LocalDate.of(2026, 11, 23);
  private static final LocalDate DAY_27 = LocalDate.of(2026, 11, 27);
  private static final LocalDate DAY_28 = LocalDate.of(2026, 11, 28);

  private final ApplicationContextRunner backfillContexts =
      new ApplicationContextRunner()
          .withUserConfiguration(AnalyticsBackfillRunner.class)
          .withBean(AnalyticsRollupService.class, () -> mock(AnalyticsRollupService.class));

  @Autowired private AnalyticsRollupJob job;
  @Autowired private LockProvider lockProvider;
  @Autowired private AnalyticsRollupService rollup;
  @Autowired private RunDailyStatRepository stats;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private ProjectRepository projects;
  @Autowired private JdbcClient jdbc;

  private Project p;

  @BeforeEach
  void setUp() {
    clearTables();
    User user =
        users.save(new User(null, 3L, "admin", null, null, "https://avatars.example.com/3"));
    Organization org =
        organizations.save(new Organization(null, null, "vcs-job", "job", "job", false, null));
    p =
        projects.save(
            new Project(
                null,
                org.getId(),
                "job/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                user.getId()));
    jdbc.sql(
            "insert into project_configs (id, project_id, version, version_strategy, created_by,"
                + " created_at) values (:id, :project, 1, 'EMITKIT_MANAGED', :by, now())")
        .param("id", Ids.newUlid())
        .param("project", p.getId())
        .param("by", user.getId())
        .update();
  }

  /**
   * Deletes the lock row and resets ShedLock's in-process record cache. ShedLock skips its insert
   * for a lock name it has seen, so a deleted row without a cache reset makes the next run skip.
   */
  @AfterEach
  void releaseLock() {
    jdbc.sql("delete from shedlock where name = :name").param("name", LOCK_NAME).update();
    ((StorageBasedLockProvider) lockProvider).clearCache();
    clearTables();
  }

  @Test
  void nightlyRollsUpTheLastSevenDays() {
    insertRun(DAY_20.atTime(12, 0).toInstant(ZoneOffset.UTC));
    insertRun(DAY_21.atTime(12, 0).toInstant(ZoneOffset.UTC));
    insertRun(DAY_27.atTime(12, 0).toInstant(ZoneOffset.UTC));
    insertRun(DAY_28.atTime(0, 5).toInstant(ZoneOffset.UTC));

    job.run();

    assertThat(stats.findById(key(DAY_20))).isEmpty();
    assertThat(stats.findById(key(DAY_21))).isPresent();
    assertThat(stats.findById(key(DAY_27)).orElseThrow().getStatusCounts())
        .isEqualTo(Map.of("SUCCESS", 1));
    assertThat(stats.findById(key(DAY_28))).isEmpty();
  }

  @Test
  void lockPreventsSecondConcurrentRun() {
    insertRun(Instant.parse("2026-11-27T12:00:00Z"));
    holdLockElsewhere();

    job.run();

    assertThat(stats.count()).isZero();
  }

  @Test
  void backfillRange_fillsEveryDayInclusive() {
    for (LocalDate day : List.of(DAY_19, DAY_20, DAY_21, DAY_22, DAY_23)) {
      insertRun(day.atTime(12, 0).toInstant(ZoneOffset.UTC));
    }

    new AnalyticsBackfillRunner(rollup, "2026-11-20", "2026-11-22")
        .run(new DefaultApplicationArguments());

    assertThat(stats.count()).isEqualTo(3);
    assertThat(stats.findById(key(DAY_19))).isEmpty();
    assertThat(stats.findById(key(DAY_20))).isPresent();
    assertThat(stats.findById(key(DAY_21))).isPresent();
    assertThat(stats.findById(key(DAY_22))).isPresent();
    assertThat(stats.findById(key(DAY_23))).isEmpty();
  }

  @Test
  void backfillRunnerIsInactiveWithoutProperty() {
    backfillContexts.run(ctx -> assertThat(ctx).doesNotHaveBean(AnalyticsBackfillRunner.class));

    backfillContexts
        .withPropertyValues(
            "emitkit.analytics.backfill.from=2026-11-20",
            "emitkit.analytics.backfill.to=2026-11-22")
        .run(ctx -> assertThat(ctx).hasSingleBean(AnalyticsBackfillRunner.class));
  }

  @Test
  void backfillRejectsFromAfterTo() {
    assertThatThrownBy(() -> new AnalyticsBackfillRunner(rollup, "2026-11-22", "2026-11-20"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("after");
    assertThat(stats.count()).isZero();
  }

  @Test
  void backfillRejectsFromWithoutTo() {
    assertThatThrownBy(() -> new AnalyticsBackfillRunner(rollup, "2026-11-20", ""))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("backfill.to");
  }

  private RunDailyStatKey key(LocalDate day) {
    return new RunDailyStatKey(p.getId(), day);
  }

  private void insertRun(Instant createdAt) {
    jdbc.sql(
            "insert into generation_runs (id, project_id, config_id, trigger, status, created_at,"
                + " started_at, finished_at)"
                + " values (:id, :project, (select id from project_configs where project_id ="
                + " :project limit 1), 'MANUAL', 'SUCCESS', :created, :created, :finished)")
        .param("id", Ids.newUlid())
        .param("project", p.getId())
        .param("created", Timestamp.from(createdAt))
        .param("finished", Timestamp.from(createdAt.plusSeconds(10)))
        .update();
  }

  private void holdLockElsewhere() {
    jdbc.sql(
            "insert into shedlock (name, lock_until, locked_at, locked_by)"
                + " values (:name, now() + interval '10 minutes', now(), 'other-replica')"
                + " on conflict (name) do update set lock_until = excluded.lock_until,"
                + " locked_at = excluded.locked_at, locked_by = excluded.locked_by")
        .param("name", LOCK_NAME)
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
