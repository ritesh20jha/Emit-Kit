package dev.emitkit.domain;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Seeds one organization, project, run and ON_MERGE TypeScript target for the publish job tests.
 * Abstract, so JUnit does not run it as a test class; each subclass adds its own {@code @Import}
 * and tests.
 */
abstract class PublishJobFixture extends PostgresIT {

  static final Instant EPOCH = Instant.parse("2026-12-01T10:00:00Z");
  static final String URL = "https://registry.npmjs.org/acme/1.0.0";
  static final String LOG = "publish-logs/org/job.log";

  @Autowired protected UserRepository users;
  @Autowired protected OrganizationRepository orgs;
  @Autowired protected ProjectRepository projects;
  @Autowired protected ProjectConfigRepository configs;
  @Autowired protected SpecSourceRepository specSources;
  @Autowired protected GenerationRunRepository runs;
  @Autowired protected PublishCredentialRepository credentials;
  @Autowired protected ProjectPublishTargetRepository targets;
  @Autowired protected PublishJobRecordRepository jobs;
  @Autowired protected PublishJobFinisher finisher;

  @PersistenceContext protected EntityManager em;

  protected User user;
  protected Organization org;
  protected Project project;
  protected GenerationRun run;
  protected ProjectPublishTarget target;

  /**
   * Seeds the fixture with the given GitHub ids. Each test class passes its own, so the rows of two
   * classes never share a GitHub identity.
   */
  protected void seedFixture(long githubUserId, String githubOrgId) {
    user =
        users.saveAndFlush(
            new User(null, githubUserId, "octocat", "Octo", "o@example.com", "https://a"));
    org =
        orgs.saveAndFlush(
            new Organization(null, "github", githubOrgId, "acme", "acme", false, null));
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
    SpecSource defaultSource = specSources.findDefault(project.getId()).orElseThrow();
    run =
        runs.saveAndFlush(
            new GenerationRun(
                null, project.getId(), config.getId(), RunTrigger.MANUAL, false, EPOCH));
    PublishCredential credential =
        credentials.saveAndFlush(
            new PublishCredential(
                null, org.getId(), PublishRegistry.NPM, "ci", "enc", "{}", user.getId()));
    target =
        targets.saveAndFlush(
            new ProjectPublishTarget(
                null,
                project.getId(),
                defaultSource.getId(),
                PublishGenerator.TYPESCRIPT,
                credential.getId(),
                PublishMode.ON_MERGE));
  }

  protected PublishJobRecord queuedJob() {
    return jobs.saveAndFlush(new PublishJobRecord(null, run.getId(), target.getId()));
  }
}
