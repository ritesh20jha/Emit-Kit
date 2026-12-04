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

/** Schema and mapping tests for V11 spec_sources (SRC-01). */
class SRC01SpecSourcesIT extends PostgresIT {

  private static final Instant EPOCH = Instant.parse("2026-11-01T10:00:00Z");

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private SpecSourceRepository sources;
  @Autowired private SpecSnapshotRepository snapshots;
  @Autowired private GenerationRunRepository runs;
  @Autowired private SdkVersionRepository versions;
  @Autowired private JdbcTemplate jdbc;

  @PersistenceContext private EntityManager em;

  private User user;
  private Organization org;
  private Project project;
  private ProjectConfig config;

  @BeforeEach
  void seed() {
    user = users.saveAndFlush(new User(null, 1L, "octocat", "Octo", "o@example.com", "https://a"));
    org = orgs.saveAndFlush(new Organization(null, "github", "900", "acme", "acme", false, null));
    project = newProject("acme/api");
    config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, user.getId()));
  }

  @Test
  void slugUniquePerProject() {
    sources.saveAndFlush(billingSource(project.getId()));

    assertThatThrownBy(() -> sources.saveAndFlush(billingSource(project.getId())))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("spec_sources_project_slug_key");
  }

  @Test
  void kindFieldsCheck_rejectsUrlWithSpecPath() {
    SpecSource source =
        new SpecSource(
            null,
            project.getId(),
            "External",
            "external",
            SpecSourceKind.URL,
            "openapi.yaml",
            "https://x.test/a.yaml");

    assertThatThrownBy(() -> sources.saveAndFlush(source))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("spec_sources_kind_fields_check");
  }

  @Test
  void kindFieldsCheck_rejectsRepoFileWithAuthHeader() {
    SpecSource source = billingSource(project.getId());
    source.setUrlAuthHeaderEnc("vault:v1:x");

    assertThatThrownBy(() -> sources.saveAndFlush(source))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("spec_sources_kind_fields_check");
  }

  @Test
  void slugFormat_rejectsUppercaseAndLeadingHyphen() {
    // A failed statement aborts the PostgreSQL transaction, so each rejected insert runs in its own
    // savepoint and the test transaction survives for the second check.
    assertRejected(
        new SpecSource(
            null,
            project.getId(),
            "Billing",
            "Billing",
            SpecSourceKind.REPO_FILE,
            "specs/billing.yaml",
            null),
        "spec_sources_slug_check");
    assertRejected(
        new SpecSource(
            null,
            project.getId(),
            "Billing",
            "-billing",
            SpecSourceKind.REPO_FILE,
            "specs/billing.yaml",
            null),
        "spec_sources_slug_check");
  }

  @Test
  void newProject_getsDefaultSourceFromTrigger() {
    Project web = newProject("acme/web");

    SpecSource fromTrigger = sources.findDefault(web.getId()).orElseThrow();

    assertThat(fromTrigger.getSpecPath()).isEqualTo("openapi.yaml");
    assertThat(fromTrigger.getKind()).isEqualTo(SpecSourceKind.REPO_FILE);
    assertThat(fromTrigger.getName()).isEqualTo("Default");
    assertThat(fromTrigger.isDefault()).isTrue();
    assertThat(fromTrigger.getId()).matches("^[0-7][0-9A-HJKMNP-TV-Z]{25}$");
  }

  @Test
  void newProjectWithoutSpecPath_getsNoTriggerSource() {
    String id = Ids.newUlid();
    jdbc.update(
        "INSERT INTO projects (id, org_id, repo_full_name, spec_path, default_branch, output_mode,"
            + " created_by, created_at, updated_at)"
            + " VALUES (?, ?, 'acme/code-first', NULL, 'main', 'APPEND', ?, now(), now())",
        id,
        org.getId(),
        user.getId());

    assertThat(sources.findDefault(id)).isEmpty();
  }

  @Test
  void projectHardDelete_cascadesDefaultSource() {
    // No config and no runs, so the trigger-made source is the only row that references the
    // project.
    Project web = newProject("acme/web");
    assertThat(sources.findDefault(web.getId())).isPresent();

    projects.deleteById(web.getId());
    em.flush();

    assertThat(
            jdbc.queryForObject(
                "select count(*) from spec_sources where project_id = ?",
                Integer.class,
                web.getId()))
        .isZero();
    assertThat(projects.findById(web.getId())).isEmpty();
  }

  @Test
  void runWithoutSourceId_getsProjectDefaultFromTrigger() {
    GenerationRun run = run(null, RunStatus.QUEUED, at(1));
    em.clear();

    GenerationRun reloaded = runs.findById(run.getId()).orElseThrow();

    assertThat(reloaded.getSpecSourceId()).isEqualTo(defaultSourceId(project.getId()));
  }

  @Test
  void snapshotAndVersionWithoutSourceId_getDefaultFromTrigger() {
    GenerationRun run = run(null, RunStatus.SUCCESS, at(1));
    SpecSnapshot snapshot =
        snapshots.saveAndFlush(
            new SpecSnapshot(null, project.getId(), "hash-1", "openapi: 3.1.0", "{}", "1.0.0"));
    SdkVersion version =
        versions.saveAndFlush(
            new SdkVersion(
                null, project.getId(), "1.0.0", run.getId(), ChangeType.MAJOR, "initial", at(1)));
    em.clear();

    String defaultId = defaultSourceId(project.getId());
    assertThat(snapshots.findById(snapshot.getId()))
        .hasValueSatisfying(s -> assertThat(s.getSpecSourceId()).isEqualTo(defaultId));
    assertThat(versions.findById(version.getId()))
        .hasValueSatisfying(v -> assertThat(v.getSpecSourceId()).isEqualTo(defaultId));
  }

  @Test
  void explicitSourceId_isKeptByTrigger() {
    SpecSource billing = sources.saveAndFlush(billingSource(project.getId()));
    GenerationRun run = run(billing.getId(), RunStatus.QUEUED, at(1));
    em.clear();

    String stored = runs.findById(run.getId()).orElseThrow().getSpecSourceId();

    assertThat(stored).isEqualTo(billing.getId());
    assertThat(stored).isNotEqualTo(defaultSourceId(project.getId()));
  }

  @Test
  void snapshotHash_uniquePerSourceNotPerProject() {
    SpecSource billing = sources.saveAndFlush(billingSource(project.getId()));
    snapshots.saveAndFlush(snapshot(project.getId(), "hash-1", null));
    snapshots.saveAndFlush(snapshot(project.getId(), "hash-1", billing.getId()));
    em.clear();

    assertThat(
            snapshots.findBySpecSourceIdAndContentHash(defaultSourceId(project.getId()), "hash-1"))
        .hasValueSatisfying(
            s -> assertThat(s.getSpecSourceId()).isEqualTo(defaultSourceId(project.getId())));
    assertThat(snapshots.findBySpecSourceIdAndContentHash(billing.getId(), "hash-1"))
        .hasValueSatisfying(s -> assertThat(s.getSpecSourceId()).isEqualTo(billing.getId()));

    assertThatThrownBy(
            () -> snapshots.saveAndFlush(snapshot(project.getId(), "hash-1", billing.getId())))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("spec_snapshots_source_content_hash_key");
  }

  @Test
  void sdkVersion_uniquePerSourceNotPerProject() {
    SpecSource billing = sources.saveAndFlush(billingSource(project.getId()));
    GenerationRun defaultRun = run(null, RunStatus.SUCCESS, at(1));
    GenerationRun billingRun = run(billing.getId(), RunStatus.SUCCESS, at(2));
    versions.saveAndFlush(version(defaultRun, null, "1.0.0"));
    versions.saveAndFlush(version(billingRun, billing.getId(), "1.0.0"));

    assertThatThrownBy(() -> versions.saveAndFlush(version(defaultRun, null, "1.0.0")))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("sdk_versions_source_version_key");
  }

  @Test
  void findLastSuccessfulNonDryRunBySpecSourceId_ignoresOtherSources() {
    SpecSource billing = sources.saveAndFlush(billingSource(project.getId()));
    run(null, RunStatus.SUCCESS, at(1));
    run(billing.getId(), RunStatus.SUCCESS, at(2));
    em.clear();

    assertThat(runs.findLastSuccessfulNonDryRunBySpecSourceId(defaultSourceId(project.getId())))
        .get()
        .extracting(GenerationRun::getCreatedAt)
        .isEqualTo(at(1));
    assertThat(runs.findLastSuccessfulNonDryRunBySpecSourceId(billing.getId()))
        .get()
        .extracting(GenerationRun::getCreatedAt)
        .isEqualTo(at(2));
  }

  @Test
  void existsBySpecSourceIdAndVersion_scopesToSource() {
    SpecSource billing = sources.saveAndFlush(billingSource(project.getId()));
    GenerationRun billingRun = run(billing.getId(), RunStatus.SUCCESS, at(1));
    versions.saveAndFlush(version(billingRun, billing.getId(), "2.0.0"));

    assertThat(versions.existsBySpecSourceIdAndVersion(defaultSourceId(project.getId()), "2.0.0"))
        .isFalse();
    assertThat(versions.existsBySpecSourceIdAndVersion(billing.getId(), "2.0.0")).isTrue();
  }

  @Test
  void tagPrefix_defaultKeepsV1Names_otherSourcesAreSlugged() {
    SpecSource billing = sources.saveAndFlush(billingSource(project.getId()));
    SpecSource defaultSource = sources.findDefault(project.getId()).orElseThrow();

    assertThat(defaultSource.tagPrefix("sdk")).isEqualTo("sdk/v");
    assertThat(defaultSource.tagPrefix("mcp")).isEqualTo("mcp/v");
    assertThat(billing.tagPrefix("sdk")).isEqualTo("billing/sdk/v");
    assertThat(billing.tagPrefix("mcp")).isEqualTo("billing/mcp/v");
  }

  private Project newProject(String repoFullName) {
    return projects.saveAndFlush(
        new Project(
            null,
            org.getId(),
            repoFullName,
            "openapi.yaml",
            "main",
            OutputMode.APPEND,
            user.getId()));
  }

  private String defaultSourceId(String projectId) {
    return sources.findDefault(projectId).orElseThrow().getId();
  }

  private static SpecSource billingSource(String projectId) {
    return new SpecSource(
        null,
        projectId,
        "Billing",
        "billing",
        SpecSourceKind.REPO_FILE,
        "specs/billing.yaml",
        null);
  }

  /** Saves a run in the given source; a {@code null} source is left for the trigger to fill. */
  private GenerationRun run(String specSourceId, RunStatus status, Instant createdAt) {
    GenerationRun run =
        new GenerationRun(
            null, project.getId(), config.getId(), RunTrigger.MANUAL, false, createdAt);
    run.setSpecSourceId(specSourceId);
    run.setStatus(status);
    return runs.saveAndFlush(run);
  }

  private SdkVersion version(GenerationRun run, String specSourceId, String version) {
    SdkVersion sdkVersion =
        new SdkVersion(
            null,
            project.getId(),
            version,
            run.getId(),
            ChangeType.MINOR,
            "changelog",
            run.getCreatedAt());
    sdkVersion.setSpecSourceId(specSourceId);
    return sdkVersion;
  }

  private static SpecSnapshot snapshot(String projectId, String contentHash, String specSourceId) {
    SpecSnapshot snapshot =
        new SpecSnapshot(null, projectId, contentHash, "openapi: 3.1.0", "{}", "1.0.0");
    snapshot.setSpecSourceId(specSourceId);
    return snapshot;
  }

  /**
   * Saves a source that must be rejected by the named constraint. The insert runs after a
   * savepoint, which is rolled back afterwards, and the persistence context is cleared so the
   * failed entity is not flushed again.
   */
  private void assertRejected(SpecSource source, String constraint) {
    jdbc.execute("SAVEPOINT rejected_source");
    try {
      assertThatThrownBy(() -> sources.saveAndFlush(source))
          .isInstanceOf(DataIntegrityViolationException.class)
          .hasMessageContaining(constraint);
    } finally {
      jdbc.execute("ROLLBACK TO SAVEPOINT rejected_source");
      em.clear();
    }
  }

  private static Instant at(int seconds) {
    return EPOCH.plusSeconds(seconds);
  }
}
