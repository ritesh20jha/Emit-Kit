package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.id.Ids;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** PublishFinished emission from PublishJobFinisher.finish (PUB-07). */
@Import({PublishJobFinisher.class, DomainEventPublisher.class})
class PublishFinishedEmissionIT extends PostgresIT {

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
  @Autowired private OutboxEventRepository outbox;
  @Autowired private PublishJobFinisher finisher;

  @PersistenceContext private EntityManager em;

  private User user;
  private Organization org;
  private Project project;
  private GenerationRun run;
  private ProjectPublishTarget target;

  @BeforeEach
  void seed() {
    user = users.saveAndFlush(new User(null, 2L, "octocat", "Octo", "o@example.com", "https://a"));
    org = orgs.saveAndFlush(new Organization(null, "github", "901", "acme", "acme", false, null));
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

  @Test
  void finish_succeeded_setsStatusAndEmitsPublishFinishedOnce() {
    PublishJobRecord job = queuedJob();

    finisher.finish(job.getId(), PublishJobStatus.SUCCEEDED, URL, LOG, null);

    List<PublishFinished> events = publishFinishedFor(job.getId());
    assertThat(events).hasSize(1);
    PublishFinished event = events.get(0);
    assertThat(event.id()).isNotBlank();
    assertThat(event.orgId()).isEqualTo(org.getId());
    assertThat(event.occurredAt())
        .isEqualTo(jobs.findById(job.getId()).orElseThrow().getFinishedAt());
    assertThat(event.publishJobId()).isEqualTo(job.getId());
    assertThat(event.projectId()).isEqualTo(project.getId());
    assertThat(event.targetId()).isEqualTo(target.getId());
    assertThat(event.registry()).isEqualTo("NPM");
    assertThat(event.status()).isEqualTo("SUCCEEDED");
    assertThat(event.registryUrl()).isEqualTo(URL);
    assertThat(event.failureCode()).isNull();
    assertThat(jobs.findById(job.getId()).orElseThrow().getStatus())
        .isEqualTo(PublishJobStatus.SUCCEEDED);
  }

  @Test
  void finish_failed_carriesFailureCode() {
    PublishJobRecord job = queuedJob();

    finisher.finish(job.getId(), PublishJobStatus.FAILED, null, LOG, "NPM_REJECTED");

    List<PublishFinished> events = publishFinishedFor(job.getId());
    assertThat(events).hasSize(1);
    assertThat(events.get(0).status()).isEqualTo("FAILED");
    assertThat(events.get(0).failureCode()).isEqualTo("NPM_REJECTED");
    assertThat(events.get(0).registryUrl()).isNull();
  }

  @Test
  void finish_skipped_emitsNoEvent() {
    PublishJobRecord job = queuedJob();

    finisher.finish(job.getId(), PublishJobStatus.SKIPPED, null, null, null);

    assertThat(jobs.findById(job.getId()).orElseThrow().getStatus())
        .isEqualTo(PublishJobStatus.SKIPPED);
    assertThat(publishFinishedFor(job.getId())).isEmpty();
  }

  @Test
  void redeliveredFinish_changesNothingAndEmitsNoSecondEvent() {
    PublishJobRecord job = queuedJob();
    finisher.finish(job.getId(), PublishJobStatus.SUCCEEDED, URL, LOG, null);
    em.flush();

    finisher.finish(job.getId(), PublishJobStatus.FAILED, null, null, "NPM_REJECTED");

    List<PublishFinished> events = publishFinishedFor(job.getId());
    assertThat(events).hasSize(1);
    assertThat(events.get(0).status()).isEqualTo("SUCCEEDED");
    assertThat(events.get(0).failureCode()).isNull();
  }

  @Test
  void finish_unknownJob_notFound() {
    String unknown = Ids.newUlid();

    assertThatThrownBy(() -> finisher.finish(unknown, PublishJobStatus.SUCCEEDED, URL, LOG, null))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
    assertThat(publishFinishedFor(unknown)).isEmpty();
  }

  @Test
  void finish_ofSoftDeletedProject_stillFinishesAndEmits() {
    project.markDeleted(Instant.now());
    projects.saveAndFlush(project);
    em.clear();
    PublishJobRecord job = queuedJob();

    finisher.finish(job.getId(), PublishJobStatus.SUCCEEDED, URL, LOG, null);

    assertThat(jobs.findById(job.getId()).orElseThrow().getStatus())
        .isEqualTo(PublishJobStatus.SUCCEEDED);
    List<PublishFinished> events = publishFinishedFor(job.getId());
    assertThat(events).hasSize(1);
    assertThat(events.get(0).orgId()).isEqualTo(org.getId());
    assertThat(events.get(0).projectId()).isEqualTo(project.getId());
  }

  /** The PublishFinished events written for one job, decoded from the outbox. */
  private List<PublishFinished> publishFinishedFor(String jobId) {
    return outbox.findAll().stream()
        .filter(row -> "PublishFinished".equals(row.getType()))
        .map(row -> (PublishFinished) DomainEventCodec.fromJson(row.getPayload()))
        .filter(event -> event.publishJobId().equals(jobId))
        .toList();
  }

  private PublishJobRecord queuedJob() {
    return jobs.saveAndFlush(new PublishJobRecord(null, run.getId(), target.getId()));
  }
}
