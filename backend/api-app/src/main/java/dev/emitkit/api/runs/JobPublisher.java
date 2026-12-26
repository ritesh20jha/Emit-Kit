package dev.emitkit.api.runs;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.messaging.GenerationJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes a run's job after its creating transaction commits. A failed send marks the run FAILED,
 * unless it has already finished, for example by a cancel that ran while the send was pending. Runs
 * created in one transaction each publish after the commit, and one failed send does not stop the
 * others.
 */
@Component
class JobPublisher {

  private static final String QUEUE_FAILURE_MESSAGE = "Could not queue run";

  private static final Logger LOG = LoggerFactory.getLogger(JobPublisher.class);

  private final RabbitTemplate rabbit;
  private final GenerationRunRepository runs;
  private final RunEvents runEvents;
  private final TransactionTemplate requiresNew;

  JobPublisher(
      RabbitTemplate rabbit,
      GenerationRunRepository runs,
      RunEvents runEvents,
      PlatformTransactionManager transactions) {
    this.rabbit = rabbit;
    this.runs = runs;
    this.runEvents = runEvents;
    this.requiresNew = new TransactionTemplate(transactions);
    this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * Publishes after the active transaction commits, or at once when none is active. A rolled-back
   * transaction publishes nothing.
   *
   * @param specSourceId the run's spec source, carried in the job for logs
   */
  void publishAfterCommit(String runId, String specSourceId) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new PublishOnCommit(runId, specSourceId));
    } else {
      publish(runId, specSourceId);
    }
  }

  /**
   * Sends one run's job at the commit. Spring stops calling the other runs' {@code afterCommit}
   * once one of them throws, so a run whose turn did not come sends in {@code afterCompletion}
   * instead. Spring logs what {@code afterCompletion} throws; {@link #publish} has already marked
   * that run FAILED, and the caller gets the failure from the run whose {@code afterCommit} threw.
   */
  private final class PublishOnCommit implements TransactionSynchronization {

    private final String runId;
    private final String specSourceId;
    private boolean sendAttempted;

    PublishOnCommit(String runId, String specSourceId) {
      this.runId = runId;
      this.specSourceId = specSourceId;
    }

    @Override
    public void afterCommit() {
      sendAttempted = true;
      publish(runId, specSourceId);
    }

    @Override
    public void afterCompletion(int status) {
      if (status == STATUS_COMMITTED && !sendAttempted) {
        sendAttempted = true;
        publish(runId, specSourceId);
      }
    }
  }

  private void publish(String runId, String specSourceId) {
    try {
      rabbit.convertAndSend(
          Queues.JOBS_EXCHANGE, Queues.JOBS_ROUTING_KEY, new GenerationJob(runId, 0, specSourceId));
    } catch (RuntimeException e) {
      LOG.error("Could not publish generation job for run {}", runId, e);
      try {
        markFailed(runId);
      } catch (RuntimeException markError) {
        LOG.error("Could not mark run {} failed", runId, markError);
        e.addSuppressed(markError);
      }
      throw new AppException(ErrorCode.INTERNAL, QUEUE_FAILURE_MESSAGE, Map.of(), e);
    }
  }

  private void markFailed(String runId) {
    requiresNew.executeWithoutResult(status ->
        runs.findByIdForUpdate(runId)
            .filter(run -> !run.getStatus().isTerminal())
            .ifPresent(run -> {
              run.setStatus(RunStatus.FAILED);
              run.setFailure(ErrorCode.INTERNAL.name(), QUEUE_FAILURE_MESSAGE);
              run.setFinishedAt(Instant.now());
              runEvents.runFinished(run);
            }));
  }
}
