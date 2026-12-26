package dev.emitkit.api.runs;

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
import dev.emitkit.common.messaging.GenerationJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunEvents;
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
 * Publishing after commit: a failed send answers INTERNAL even when the run cannot be marked FAILED
 * either, a failed send does not stop the sibling sends of its transaction, and a rolled-back
 * transaction sends nothing.
 */
class JobPublisherTest {

  @Test
  void publishFailure_withMarkFailureToo_stillAnswersInternal() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    GenerationRunRepository runs = mock(GenerationRunRepository.class);
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.JOBS_EXCHANGE), eq(Queues.JOBS_ROUTING_KEY), any(GenerationJob.class));
    when(runs.findByIdForUpdate("run-1")).thenThrow(new IllegalStateException("database down"));
    RunEvents runEvents =
        new RunEvents(mock(DomainEventPublisher.class), mock(ProjectRepository.class));
    JobPublisher publisher =
        new JobPublisher(rabbit, runs, runEvents, mock(PlatformTransactionManager.class));

    assertThatThrownBy(() -> publisher.publishAfterCommit("run-1", "source-1"))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.INTERNAL);
              assertThat(e.getMessage()).isEqualTo("Could not queue run");
              assertThat(e.getCause()).isSameAs(sendError);
            });
  }

  @Test
  void twoRunsInOneTransaction_firstSendFails_secondIsStillSent() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    AmqpConnectException sendError = new AmqpConnectException(new IOException("broker down"));
    doThrow(sendError)
        .when(rabbit)
        .convertAndSend(
            eq(Queues.JOBS_EXCHANGE),
            eq(Queues.JOBS_ROUTING_KEY),
            eq(new GenerationJob("run-1", 0, "source-1")));
    PlatformTransactionManager transactions = noResourceTransactions();
    JobPublisher publisher = publisher(rabbit, transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> {
                  publisher.publishAfterCommit("run-1", "source-1");
                  publisher.publishAfterCommit("run-2", "source-2");
                }))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.INTERNAL);
              assertThat(e.getCause()).isSameAs(sendError);
            });

    verify(rabbit)
        .convertAndSend(
            eq(Queues.JOBS_EXCHANGE),
            eq(Queues.JOBS_ROUTING_KEY),
            eq(new GenerationJob("run-2", 0, "source-2")));
  }

  @Test
  void rolledBackTransaction_publishesNothing() {
    RabbitTemplate rabbit = mock(RabbitTemplate.class);
    PlatformTransactionManager transactions = noResourceTransactions();
    JobPublisher publisher = publisher(rabbit, transactions);

    assertThatThrownBy(() ->
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> {
                  publisher.publishAfterCommit("run-1", "source-1");
                  throw new IllegalStateException("caller failed after create");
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

  private static JobPublisher publisher(
      RabbitTemplate rabbit, PlatformTransactionManager transactions) {
    GenerationRunRepository runs = mock(GenerationRunRepository.class);
    RunEvents runEvents =
        new RunEvents(mock(DomainEventPublisher.class), mock(ProjectRepository.class));
    return new JobPublisher(rabbit, runs, runEvents, transactions);
  }
}
