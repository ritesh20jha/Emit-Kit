package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.PersistenceException;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ANL01StepTimingIT extends PostgresIT {

  private static final Instant T0 = Instant.parse("2026-11-01T10:00:00Z");
  private static final Instant T1 = T0.plusSeconds(1);
  private static final Instant T2 = T0.plusSeconds(2);
  private static final Instant T3 = T0.plusSeconds(3);

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private GenerationRunStepRepository steps;

  @PersistenceContext private EntityManager em;

  private GenerationRun run;

  @BeforeEach
  void seed() {
    User user =
        users.saveAndFlush(new User(null, 1L, "octocat", "Octo", "o@example.com", "https://a"));
    Organization org =
        orgs.saveAndFlush(new Organization(null, "github", "900", "acme", "acme", false, null));
    Project project =
        projects.saveAndFlush(
            new Project(
                null,
                org.getId(),
                "acme/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                user.getId()));
    ProjectConfig config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, user.getId()));
    run =
        runs.saveAndFlush(
            new GenerationRun(null, project.getId(), config.getId(), RunTrigger.MANUAL, false, T0));
  }

  @Test
  void stepRowKeyedByRunAndStep() {
    assertThat(steps.insertSkippedIfAbsent(run.getId(), "FETCH_SPEC", T0)).isEqualTo(1);
    assertThat(steps.insertSkippedIfAbsent(run.getId(), "FETCH_SPEC", T1))
        .isZero(); // ON CONFLICT DO NOTHING
  }

  @Test
  void stepCheckRejectsUnknownStepName() {
    assertThatThrownBy(() ->
            em.createNativeQuery(
                    "insert into generation_run_steps (run_id, step, status, started_at)"
                        + " values (:r, 'BOGUS', 'RUNNING', now())")
                .setParameter("r", run.getId())
                .executeUpdate())
        .isInstanceOf(PersistenceException.class);
  }

  @Test
  void upsertStarted_afterFinish_resetsTheRowForTheRetry() {
    steps.upsertStarted(run.getId(), "FETCH_SPEC", T1);
    steps.finish(run.getId(), "FETCH_SPEC", "FAILED", T2);
    steps.upsertStarted(run.getId(), "FETCH_SPEC", T3);
    em.clear();

    GenerationRunStep row = steps.findByKeyRunId(run.getId()).get(0);
    assertThat(row.getStatus()).isEqualTo(StepRunStatus.RUNNING);
    assertThat(row.getStartedAt()).isEqualTo(T3);
    assertThat(row.getFinishedAt()).isNull();
  }

  @Test
  void finish_setsStatusAndFinishedAt() {
    steps.upsertStarted(run.getId(), "FETCH_SPEC", T1);
    steps.finish(run.getId(), "FETCH_SPEC", "SUCCESS", T2);
    em.clear();

    GenerationRunStep row = steps.findByKeyRunId(run.getId()).get(0);
    assertThat(row.getStatus()).isEqualTo(StepRunStatus.SUCCESS);
    assertThat(row.getFinishedAt()).isEqualTo(T2);
  }
}
