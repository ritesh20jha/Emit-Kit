package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.id.Ids;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Schema and mapping tests for V10 run model v2 (RUN-06): trigger values, source ref, PR preview.
 */
class GenerationRunV2IT extends PostgresIT {

  private static final Instant EPOCH = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private JdbcTemplate jdbc;

  @PersistenceContext private EntityManager em;

  private Project project;
  private ProjectConfig config;

  @BeforeEach
  void seed() {
    User user =
        users.saveAndFlush(new User(null, 1L, "octocat", "Octo", "o@example.com", "https://a"));
    Organization org =
        orgs.saveAndFlush(new Organization(null, "github", "900", "acme", "acme", false, null));
    project =
        projects.saveAndFlush(
            new Project(
                null,
                org.getId(),
                "acme/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                user.getId()));
    config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, user.getId()));
  }

  @Test
  void scheduleTrigger_persistsAndReadsBack() {
    GenerationRun run = saveRun(RunTrigger.SCHEDULE);
    em.clear();

    assertThat(runs.findById(run.getId()).orElseThrow().getTrigger())
        .isEqualTo(RunTrigger.SCHEDULE);
  }

  @Test
  void prPreviewTrigger_persistsAndReadsBack() {
    GenerationRun run = saveRun(RunTrigger.PR_PREVIEW);
    em.clear();

    assertThat(runs.findById(run.getId()).orElseThrow().getTrigger())
        .isEqualTo(RunTrigger.PR_PREVIEW);
  }

  @Test
  void unknownTriggerName_rejectedByCheck() {
    String id = Ids.newUlid();

    assertThatThrownBy(() ->
            jdbc.update(
                "INSERT INTO generation_runs (id, project_id, config_id, trigger, status,"
                    + " created_at) VALUES (?, ?, ?, 'CRON', 'QUEUED', now())",
                id,
                project.getId(),
                config.getId()))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("generation_runs_trigger_check");
  }

  @Test
  void sourceRefAndPreviewPr_defaultNull() {
    GenerationRun run = saveRun(RunTrigger.MANUAL);
    em.clear();

    GenerationRun reloaded = runs.findById(run.getId()).orElseThrow();

    assertThat(reloaded.getSourceRef()).isNull();
    assertThat(reloaded.getPreviewPrNumber()).isNull();
  }

  @Test
  void sourceRefAndPreviewPr_persistWhenSet() {
    String sourceRef = "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0";
    GenerationRun run =
        new GenerationRun(
            null, project.getId(), config.getId(), RunTrigger.PR_PREVIEW, false, EPOCH);
    run.setSourceRef(sourceRef);
    run.setPreviewPrNumber(42);
    runs.saveAndFlush(run);
    em.clear();

    GenerationRun reloaded = runs.findById(run.getId()).orElseThrow();

    assertThat(reloaded.getSourceRef()).isEqualTo(sourceRef);
    assertThat(reloaded.getPreviewPrNumber()).isEqualTo(42);
  }

  private GenerationRun saveRun(RunTrigger trigger) {
    return runs.saveAndFlush(
        new GenerationRun(null, project.getId(), config.getId(), trigger, false, EPOCH));
  }
}
