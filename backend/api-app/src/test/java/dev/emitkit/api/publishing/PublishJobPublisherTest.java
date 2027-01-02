package dev.emitkit.api.publishing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.PublishJobFinisher;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishJobStatus;
import java.io.IOException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishing after commit: a failed send of one job does not stop the sends of its sibling jobs, a
 * failed send of a new job marks it FAILED while it is QUEUED, a job a worker already claimed stays
 * as it is, a failed re-send leaves its job alone, and a rolled-back transaction sends nothing.
 */
class PublishJobPublisherTest {

  @Test
  void twoJobsInOneTransaction_firstSendFails_secondIsStillSent() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PublishJobFinisher finisher = mock(PublishJobFinisher.class);
    PublishJobRecordRepository jobs = queuedJobs("job-1");
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE),
            eq(Queues.PUBLISH_ROUTING_KEY),
            eq(new PublishJob("job-1", 1)));
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher = new PublishJobPublisher(rabbit, finisher, jobs, transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> {
                  publisher.publishAfterCommit("job-1");
                  publisher.publishAfterCommit("job-2");
                }))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.INTERNAL);
              assertThat(e.getMessage()).isEqualTo("Could not queue publish job");
              assertThat(e.getCause()).isSameAs(sendError);
            });

    verify(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE),
            eq(Queues.PUBLISH_ROUTING_KEY),
            eq(new PublishJob("job-2", 1)));
    verify(finisher)
        .finish("job-1", PublishJobStatus.FAILED, null, null, ErrorCode.INTERNAL.name());
  }

  @Test
  void failedSend_marksJobFailedAndThrowsInternal() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PublishJobFinisher finisher = mock(PublishJobFinisher.class);
    PublishJobRecordRepository jobs = queuedJobs("job-1");
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher = new PublishJobPublisher(rabbit, finisher, jobs, transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> publisher.publishAfterCommit("job-1")))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.INTERNAL);
              assertThat(e.getCause()).isSameAs(sendError);
            });

    verify(finisher)
        .finish("job-1", PublishJobStatus.FAILED, null, null, ErrorCode.INTERNAL.name());
  }

  @Test
  void firstSendFails_jobAlreadyRunning_leavesItRunningAndNeverCallsTheFinisher() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PublishJobFinisher finisher = mock(PublishJobFinisher.class);
    PublishJobRecord running = new PublishJobRecord("job-1", "run-1", "target-1");
    running.markRunning();
    PublishJobRecordRepository jobs = mock(PublishJobRecordRepository.class);
    when(jobs.findByIdForUpdate("job-1")).thenReturn(Optional.of(running));
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher = new PublishJobPublisher(rabbit, finisher, jobs, transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> publisher.publishAfterCommit("job-1")))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.INTERNAL);
              assertThat(e.getMessage()).isEqualTo("Could not queue publish job");
              assertThat(e.getCause()).isSameAs(sendError);
            });

    assertThat(running.getStatus()).isEqualTo(PublishJobStatus.RUNNING);
    verifyNoInteractions(finisher);
  }

  @Test
  void failedResend_neverCallsTheFinisher_andAnswersInternal() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PublishJobFinisher finisher = mock(PublishJobFinisher.class);
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher =
        new PublishJobPublisher(
            rabbit, finisher, mock(PublishJobRecordRepository.class), transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> publisher.resendAfterCommit("job-1")))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.INTERNAL);
              assertThat(e.getMessage()).isEqualTo("Could not queue publish job");
              assertThat(e.getCause()).isSameAs(sendError);
            });

    verifyNoInteractions(finisher);
  }

  @Test
  void failedSend_withMarkFailedAlsoFailing_stillAnswersInternal() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PublishJobFinisher finisher = mock(PublishJobFinisher.class);
    PublishJobRecordRepository jobs = queuedJobs("job-1");
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    doThrow(new IllegalStateException("database down"))
        .when(finisher)
        .finish(any(), any(), any(), any(), any());
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher = new PublishJobPublisher(rabbit, finisher, jobs, transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> publisher.publishAfterCommit("job-1")))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.INTERNAL);
              assertThat(e.getCause()).isSameAs(sendError);
              assertThat(e.getCause().getSuppressed()).hasSize(1);
            });
  }

  @Test
  void sendWaitsForCommit() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher =
        new PublishJobPublisher(
            rabbit,
            mock(PublishJobFinisher.class),
            mock(PublishJobRecordRepository.class),
            transactions);

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> {
          publisher.publishAfterCommit("job-1");
          verifyNoInteractions(rabbit);
        });

    verify(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE),
            eq(Queues.PUBLISH_ROUTING_KEY),
            eq(new PublishJob("job-1", 1)));
  }

  @Test
  void rolledBackTransaction_sendsNothing() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher =
        new PublishJobPublisher(
            rabbit,
            mock(PublishJobFinisher.class),
            mock(PublishJobRecordRepository.class),
            transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> {
                  publisher.publishAfterCommit("job-1");
                  throw new IllegalStateException("caller failed after enqueue");
                }))
        .isInstanceOf(IllegalStateException.class);

    verifyNoInteractions(rabbit);
  }

  /** A job repository whose row lock finds the job as QUEUED, as a fresh insert leaves it. */
  private static PublishJobRecordRepository queuedJobs(String jobId) {
    PublishJobRecordRepository jobs = mock(PublishJobRecordRepository.class);
    when(jobs.findByIdForUpdate(jobId))
        .thenReturn(Optional.of(new PublishJobRecord(jobId, "run-1", "target-1")));
    return jobs;
  }

  /** A transaction manager with no resource: it runs the synchronizations a commit runs. */
  private static PlatformTransactionManager noResourceTransactions() {
    return new AbstractPlatformTransactionManager() {
      @Override
      protected Object doGetTransaction() {
        return new Object();
      }

      @Override
      protected void doBegin(Object transaction, TransactionDefinition definition) {}

      @Override
      protected void doCommit(DefaultTransactionStatus status) {}

      @Override
      protected void doRollback(DefaultTransactionStatus status) {}
    };
  }
}
