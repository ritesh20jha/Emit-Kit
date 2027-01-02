package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.id.Ids;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** Terminal-status writes for publish jobs (PUB-04). */
@Import({PublishJobFinisher.class, DomainEventPublisher.class})
class PublishJobFinisherIT extends PostgresIT {

  private static final Instant EPOCH = Instant.parse("2026-12-01T10:00:00Z");
  private static final String URL = "https://registry.npmjs.org/acme/1.0.0";
  private static final String LOG = "publish-logs/org/job.log";

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private SpecSourceRepository specSources;
  @Autowired private GenerationRunRepository runs;
  @Autowired private PublishCredentialRepository credentials;
  @Autowired private ProjectPublishTargetRepository targets;
  @Autowired private PublishJobRecordRepository jobs;
  @Autowired private PublishJobFinisher finisher;

  @PersistenceContext private EntityManager em;

  private User user;
  private Organization org;
  private GenerationRun run;
  private ProjectPublishTarget target;

  @BeforeEach
  void seed() {
    user = users.saveAndFlush(new User(null, 1L, "octocat", "Octo", "o@example.com", "https://a"));
    org = orgs.saveAndFlush(new Organization(null, "github", "900", "acme", "acme", false, null));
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

  @Test
  void finish_setsTerminalStatusUrlLogAndFinishedAt() {
    PublishJobRecord job = queuedJob();
    Instant before = Instant.now();

    finisher.finish(job.getId(), PublishJobStatus.SUCCEEDED, URL, LOG, null);

    PublishJobRecord inMemory = jobs.findById(job.getId()).orElseThrow();
    assertThat(inMemory.getFinishedAt().getNano() % 1000).isZero();
    em.flush();
    em.clear();
    PublishJobRecord saved = jobs.findById(job.getId()).orElseThrow();
    assertThat(saved.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(saved.getRegistryUrl()).isEqualTo(URL);
    assertThat(saved.getLogRef()).isEqualTo(LOG);
    assertThat(saved.getFinishedAt())
        .isBetween(before.truncatedTo(ChronoUnit.MICROS), Instant.now());
  }

  @Test
  void finish_onTerminalJob_changesNothing() {
    PublishJobRecord job = queuedJob();
    finisher.finish(job.getId(), PublishJobStatus.SUCCEEDED, URL, LOG, null);
    em.flush();
    em.clear();
    Instant finishedAt = jobs.findById(job.getId()).orElseThrow().getFinishedAt();

    finisher.finish(job.getId(), PublishJobStatus.SKIPPED, null, "publish-logs/other.log", null);
    em.flush();
    em.clear();

    PublishJobRecord again = jobs.findById(job.getId()).orElseThrow();
    assertThat(again.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(again.getRegistryUrl()).isEqualTo(URL);
    assertThat(again.getLogRef()).isEqualTo(LOG);
    assertThat(again.getFinishedAt()).isEqualTo(finishedAt);
  }

  @Test
  void finish_withNonTerminalStatus_rejected() {
    PublishJobRecord job = queuedJob();

    assertThatThrownBy(
            () -> finisher.finish(job.getId(), PublishJobStatus.RUNNING, null, null, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void finish_unknownJob_notFound() {
    assertThatThrownBy(
            () -> finisher.finish(Ids.newUlid(), PublishJobStatus.FAILED, null, null, null))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
  }

  private PublishJobRecord queuedJob() {
    return jobs.saveAndFlush(new PublishJobRecord(null, run.getId(), target.getId()));
  }
}
