package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.id.Ids;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Terminal-status writes for publish jobs (PUB-04). */
@Import({PublishJobFinisher.class, DomainEventPublisher.class})
class PublishJobFinisherIT extends PublishJobFixture {

  @BeforeEach
  void seed() {
    seedFixture(1L, "900");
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
}
