package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.PublishJobFinisher;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.storage.StorageException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

class PublishRetryRouterTest {

  private static final String JOB = "job1";
  private static final String TARGET = "tgt1";
  private static final String ORG = "org1";
  private static final String KEY = "publish-logs/org1/job1.log";
  private static final String NOTE =
      "publish gave up after 3 attempts: publish job job1 failed transiently";

  private final PublishJobRecordRepository jobs = mock(PublishJobRecordRepository.class);
  private final PublishJobPlanner planner = mock(PublishJobPlanner.class);
  private final PublishLogStore logs = mock(PublishLogStore.class);
  private final PublishJobFinisher finisher = mock(PublishJobFinisher.class);
  private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
  private final PublishRetryRouter router =
      new PublishRetryRouter(jobs, planner, logs, finisher, rabbit);

  private static TransientException transientFailure() {
    return new TransientException(
        ErrorCode.INTERNAL, "publish job job1 failed transiently", Map.of(), null);
  }

  private void jobKnownInOrg() {
    when(jobs.findById(JOB)).thenReturn(Optional.of(new PublishJobRecord(JOB, "run1", TARGET)));
    when(planner.orgIdOf(TARGET)).thenReturn(Optional.of(ORG));
  }

  @Test
  void nextAttempt_sentToRetryQueue() {
    router.route(new PublishJob(JOB, 1), transientFailure());

    verify(rabbit).convertAndSend("", Queues.PUBLISH_RETRY_QUEUE, new PublishJob(JOB, 2));
    verify(finisher, never()).finish(any(), any(), any(), any(), any());
  }

  @Test
  void giveUp_finishesThenSendsOriginalToDlq() {
    jobKnownInOrg();
    when(logs.store(ORG, JOB, NOTE)).thenReturn(KEY);
    var original = new PublishJob(JOB, Queues.MAX_ATTEMPTS);

    router.route(original, transientFailure());

    InOrder order = inOrder(finisher, rabbit);
    order
        .verify(finisher)
        .finish(JOB, PublishJobStatus.FAILED, null, KEY, "PUBLISH_RETRIES_EXHAUSTED");
    order.verify(rabbit).convertAndSend("", Queues.PUBLISH_DLQ, original);
  }

  @Test
  void giveUp_alreadyTerminalJob_doesNothing() {
    var settled = new PublishJobRecord(JOB, "run1", TARGET);
    settled.markRunning();
    settled.finish(PublishJobStatus.SUCCEEDED, "https://x/y/1", KEY, Instant.now());
    when(jobs.findById(JOB)).thenReturn(Optional.of(settled));

    router.route(new PublishJob(JOB, Queues.MAX_ATTEMPTS), transientFailure());

    verify(logs, never()).store(anyString(), anyString(), anyString());
    verify(finisher, never()).finish(any(), any(), any(), any(), any());
    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(PublishJob.class));
  }

  @Test
  void giveUp_missingJob_doesNothing() {
    when(jobs.findById(JOB)).thenReturn(Optional.empty());

    router.route(new PublishJob(JOB, Queues.MAX_ATTEMPTS), transientFailure());

    verify(logs, never()).store(anyString(), anyString(), anyString());
    verify(finisher, never()).finish(any(), any(), any(), any(), any());
    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(PublishJob.class));
  }

  @Test
  void giveUp_stillFinishesWhenNoteStorageFails() {
    jobKnownInOrg();
    when(logs.store(anyString(), anyString(), anyString()))
        .thenThrow(new StorageException("storage down", null));
    var original = new PublishJob(JOB, Queues.MAX_ATTEMPTS);

    router.route(original, transientFailure());

    verify(finisher).finish(JOB, PublishJobStatus.FAILED, null, null, "PUBLISH_RETRIES_EXHAUSTED");
    verify(rabbit).convertAndSend("", Queues.PUBLISH_DLQ, original);
  }

  @Test
  void giveUp_rawStorageFailure_stillFinishesWithNullLog_andDeadLetters() {
    jobKnownInOrg();
    when(logs.store(anyString(), anyString(), anyString()))
        .thenThrow(new IllegalStateException("s3 403 AccessDenied"));
    var original = new PublishJob(JOB, Queues.MAX_ATTEMPTS);

    router.route(original, transientFailure());

    verify(finisher).finish(JOB, PublishJobStatus.FAILED, null, null, "PUBLISH_RETRIES_EXHAUSTED");
    verify(rabbit).convertAndSend("", Queues.PUBLISH_DLQ, original);
  }

  @Test
  void giveUp_orgLookupFails_stillFinishesAndDeadLetters() {
    when(jobs.findById(JOB)).thenReturn(Optional.of(new PublishJobRecord(JOB, "run1", TARGET)));
    when(planner.orgIdOf(TARGET)).thenThrow(new IllegalStateException("db down"));
    var original = new PublishJob(JOB, Queues.MAX_ATTEMPTS);

    router.route(original, transientFailure());

    verify(finisher).finish(JOB, PublishJobStatus.FAILED, null, null, "PUBLISH_RETRIES_EXHAUSTED");
    verify(rabbit).convertAndSend("", Queues.PUBLISH_DLQ, original);
  }

  @Test
  void giveUp_cancellationInNotePath_propagates_withoutFinishing() {
    jobKnownInOrg();
    var cancelled = new CancellationException("shutdown");
    when(logs.store(anyString(), anyString(), anyString())).thenThrow(cancelled);

    assertThatThrownBy(
            () -> router.route(new PublishJob(JOB, Queues.MAX_ATTEMPTS), transientFailure()))
        .isSameAs(cancelled);
    verify(finisher, never()).finish(any(), any(), any(), any(), any());
    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(PublishJob.class));
  }
}
