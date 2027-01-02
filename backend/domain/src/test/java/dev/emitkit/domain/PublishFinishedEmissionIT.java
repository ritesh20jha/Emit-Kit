package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.id.Ids;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** PublishFinished emission from PublishJobFinisher.finish (PUB-07). */
@Import({PublishJobFinisher.class, DomainEventPublisher.class})
class PublishFinishedEmissionIT extends PublishJobFixture {

  @Autowired private OutboxEventRepository outbox;

  @BeforeEach
  void seed() {
    seedFixture(2L, "901");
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
}
