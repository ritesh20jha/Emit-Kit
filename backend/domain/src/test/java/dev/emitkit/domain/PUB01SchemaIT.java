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

/** Schema, constraint and cascade tests for the V21 publishing tables (PUB-01). */
class PUB01SchemaIT extends PostgresIT {

  private static final Instant EPOCH = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private SpecSourceRepository specSources;
  @Autowired private GenerationRunRepository runs;
  @Autowired private PublishCredentialRepository credentials;
  @Autowired private ProjectPublishTargetRepository targets;
  @Autowired private PublishJobRecordRepository jobs;
  @Autowired private JdbcTemplate jdbc;

  @PersistenceContext private EntityManager em;

  private User user;
  private Organization org;
  private Project project;
  private SpecSource defaultSource;
  private GenerationRun run;

  @BeforeEach
  void seed() {
    user = users.saveAndFlush(new User(null, 1L, "octocat", "Octo", "o@example.com", "https://a"));
    org = orgs.saveAndFlush(new Organization(null, "github", "900", "acme", "acme", false, null));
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
    ProjectConfig config =
        configs.saveAndFlush(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, user.getId()));
    // The projects insert trigger creates the default source from spec_path.
    defaultSource = specSources.findDefault(project.getId()).orElseThrow();
    run =
        runs.saveAndFlush(
            new GenerationRun(
                null, project.getId(), config.getId(), RunTrigger.MANUAL, false, EPOCH));
  }

  @Test
  void credentialNameUniquePerOrg() {
    saveCredential(org.getId(), "ci");
    Organization other =
        orgs.saveAndFlush(new Organization(null, "github", "901", "beta", "beta", false, null));
    saveCredential(other.getId(), "ci");

    assertThatThrownBy(() -> saveCredential(org.getId(), "ci"))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void registryCheck_rejectsUnknownValue() {
    assertThatThrownBy(() ->
            jdbc.update(
                "INSERT INTO publish_credentials (id, org_id, registry, name, secret_enc,"
                    + " created_by, created_at) VALUES (?, ?, 'RUBYGEMS', 'gems', 'x', ?, now())",
                Ids.newUlid(),
                org.getId(),
                user.getId()))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("publish_credentials_registry_check");
  }

  @Test
  void targetPairUniquePerSourceAndGenerator() {
    PublishCredential cred = saveCredential(org.getId(), "ci");
    saveTarget(cred.getId(), PublishGenerator.TYPESCRIPT);
    saveTarget(cred.getId(), PublishGenerator.PYTHON);

    assertThatThrownBy(() -> saveTarget(cred.getId(), PublishGenerator.TYPESCRIPT))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void targetRequiresExistingSpecSource() {
    PublishCredential cred = saveCredential(org.getId(), "ci");

    assertThatThrownBy(() ->
            targets.saveAndFlush(
                new ProjectPublishTarget(
                    null,
                    project.getId(),
                    Ids.newUlid(),
                    PublishGenerator.TYPESCRIPT,
                    cred.getId(),
                    PublishMode.ON_MERGE)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void deleteCredentialReferencedByTarget_isRestricted() {
    PublishCredential cred = saveCredential(org.getId(), "ci");
    saveTarget(cred.getId(), PublishGenerator.TYPESCRIPT);

    assertThatThrownBy(
            () -> jdbc.update("DELETE FROM publish_credentials WHERE id = ?", cred.getId()))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void publishJobRecord_defaultsAndStatusCheck() {
    PublishCredential cred = saveCredential(org.getId(), "ci");
    PublishJobRecord job =
        jobs.saveAndFlush(newJob(saveTarget(cred.getId(), PublishGenerator.TYPESCRIPT)));
    em.clear();

    PublishJobRecord reloaded = jobs.findById(job.getId()).orElseThrow();
    assertThat(reloaded.getStatus()).isEqualTo(PublishJobStatus.QUEUED);
    assertThat(reloaded.getCreatedAt()).isNotNull();
    assertThat(reloaded.getFinishedAt()).isNull();
    assertThat(reloaded.getRegistryUrl()).isNull();
    assertThat(reloaded.getLogRef()).isNull();

    assertThatThrownBy(() ->
            jdbc.update("UPDATE publish_jobs SET status = 'CANCELLED' WHERE id = ?", job.getId()))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("publish_jobs_status_check");
  }

  @Test
  void secondActiveJobForSameRunAndTarget_rejected() {
    PublishCredential cred = saveCredential(org.getId(), "ci");
    ProjectPublishTarget target = saveTarget(cred.getId(), PublishGenerator.TYPESCRIPT);
    jobs.saveAndFlush(newJob(target));

    assertThatThrownBy(() -> jobs.saveAndFlush(newJob(target)))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("publish_jobs_active_uq");
  }

  @Test
  void newJobAllowedAfterEarlierOneIsTerminal() {
    PublishCredential cred = saveCredential(org.getId(), "ci");
    ProjectPublishTarget target = saveTarget(cred.getId(), PublishGenerator.TYPESCRIPT);

    for (PublishJobStatus terminal :
        new PublishJobStatus[] {
          PublishJobStatus.SUCCEEDED, PublishJobStatus.FAILED, PublishJobStatus.SKIPPED
        }) {
      PublishJobRecord job = jobs.saveAndFlush(newJob(target));
      job.finish(terminal, null, null, EPOCH);
      jobs.saveAndFlush(job);
    }

    // The re-publish: the earlier jobs are terminal, so a new QUEUED job for the same pair is
    // allowed.
    jobs.saveAndFlush(newJob(target));

    assertThat(count("publish_jobs", "run_id", run.getId())).isEqualTo(4);
  }

  @Test
  void deletingSpecSourceCascadesToTargetsAndJobs() {
    SpecSource extra =
        specSources.saveAndFlush(
            new SpecSource(
                null,
                project.getId(),
                "Extra",
                "extra",
                SpecSourceKind.REPO_FILE,
                "extra.yaml",
                null));
    PublishCredential cred = saveCredential(org.getId(), "ci");
    ProjectPublishTarget target =
        targets.saveAndFlush(
            new ProjectPublishTarget(
                null,
                project.getId(),
                extra.getId(),
                PublishGenerator.TYPESCRIPT,
                cred.getId(),
                PublishMode.ON_MERGE));
    jobs.saveAndFlush(newJob(target));

    jdbc.update("DELETE FROM spec_sources WHERE id = ?", extra.getId());

    assertThat(count("project_publish_targets", "spec_source_id", extra.getId())).isZero();
    assertThat(count("publish_jobs", "target_id", target.getId())).isZero();
  }

  @Test
  void deletingRunCascadesToItsJobs() {
    PublishCredential cred = saveCredential(org.getId(), "ci");
    ProjectPublishTarget target = saveTarget(cred.getId(), PublishGenerator.TYPESCRIPT);
    jobs.saveAndFlush(newJob(target));

    jdbc.update("DELETE FROM generation_runs WHERE id = ?", run.getId());

    assertThat(count("publish_jobs", "run_id", run.getId())).isZero();
  }

  @Test
  void findByIdAndOrgId_returnsCredentialOnlyForItsOrg() {
    PublishCredential cred = saveCredential(org.getId(), "ci");
    em.clear();

    assertThat(credentials.findByIdAndOrgId(cred.getId(), org.getId())).isPresent();
    assertThat(credentials.findByIdAndOrgId(cred.getId(), Ids.newUlid())).isEmpty();
  }

  @Test
  void metadataIsStoredAsJsonObject() {
    PublishCredential cred =
        credentials.saveAndFlush(
            new PublishCredential(
                null,
                org.getId(),
                PublishRegistry.NPM,
                "ci",
                "enc",
                "{\"scope\":\"@acme\"}",
                user.getId()));

    assertThat(
            jdbc.queryForObject(
                "SELECT jsonb_typeof(metadata) FROM publish_credentials WHERE id = ?",
                String.class,
                cred.getId()))
        .isEqualTo("object");
  }

  @Test
  void existsByOrgIdAndName_matchesNameWithinOrg() {
    saveCredential(org.getId(), "ci");

    assertThat(credentials.existsByOrgIdAndName(org.getId(), "ci")).isTrue();
    assertThat(credentials.existsByOrgIdAndName(org.getId(), "release")).isFalse();
    assertThat(credentials.existsByOrgIdAndName(Ids.newUlid(), "ci")).isFalse();
  }

  private PublishCredential saveCredential(String orgId, String name) {
    return credentials.saveAndFlush(
        new PublishCredential(null, orgId, PublishRegistry.NPM, name, "enc", "{}", user.getId()));
  }

  private ProjectPublishTarget saveTarget(String credentialId, PublishGenerator generator) {
    return targets.saveAndFlush(
        new ProjectPublishTarget(
            null,
            project.getId(),
            defaultSource.getId(),
            generator,
            credentialId,
            PublishMode.ON_MERGE));
  }

  private PublishJobRecord newJob(ProjectPublishTarget target) {
    return new PublishJobRecord(null, run.getId(), target.getId());
  }

  private int count(String table, String column, String value) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Integer.class, value);
  }
}
