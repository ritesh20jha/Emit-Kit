package dev.emitkit.api.publishing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.PublishJobFinisher;
import dev.emitkit.domain.PublishJobStatus;
import java.io.IOException;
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
 * failed send of a new job marks it FAILED, a failed re-send leaves its job alone, and a
 * rolled-back transaction sends nothing.
 */
class PublishJobPublisherTest {

  @Test
  void twoJobsInOneTransaction_firstSendFails_secondIsStillSent() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PublishJobFinisher finisher = mock(PublishJobFinisher.class);
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE),
            eq(Queues.PUBLISH_ROUTING_KEY),
            eq(new PublishJob("job-1", 1)));
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher = new PublishJobPublisher(rabbit, finisher, transactions);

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
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher = new PublishJobPublisher(rabbit, finisher, transactions);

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
  void failedResend_neverCallsTheFinisher_andAnswersInternal() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PublishJobFinisher finisher = mock(PublishJobFinisher.class);
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher = new PublishJobPublisher(rabbit, finisher, transactions);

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
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    doThrow(new IllegalStateException("database down"))
        .when(finisher)
        .finish(any(), any(), any(), any(), any());
    PlatformTransactionManager transactions = noResourceTransactions();
    PublishJobPublisher publisher = new PublishJobPublisher(rabbit, finisher, transactions);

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
        new PublishJobPublisher(rabbit, mock(PublishJobFinisher.class), transactions);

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
        new PublishJobPublisher(rabbit, mock(PublishJobFinisher.class), transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> {
                  publisher.publishAfterCommit("job-1");
                  throw new IllegalStateException("caller failed after enqueue");
                }))
        .isInstanceOf(IllegalStateException.class);

    verifyNoInteractions(rabbit);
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
