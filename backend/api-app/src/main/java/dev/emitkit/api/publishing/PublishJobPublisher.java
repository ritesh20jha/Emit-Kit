package dev.emitkit.api.publishing;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.PublishJobFinisher;
import dev.emitkit.domain.PublishJobStatus;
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
 * Sends a publish job after its creating transaction commits. A failed send marks the job FAILED,
 * so it is not left QUEUED with no message behind it. Jobs created in one transaction each send
 * after the commit, and one failed send does not stop the others.
 */
@Component
class PublishJobPublisher {

  private static final String QUEUE_FAILURE_MESSAGE = "Could not queue publish job";

  private static final Logger LOG = LoggerFactory.getLogger(PublishJobPublisher.class);

  private final RabbitTemplate rabbit;
  private final PublishJobFinisher finisher;
  private final TransactionTemplate requiresNew;

  PublishJobPublisher(
      RabbitTemplate rabbit, PublishJobFinisher finisher, PlatformTransactionManager transactions) {
    this.rabbit = rabbit;
    this.finisher = finisher;
    this.requiresNew = new TransactionTemplate(transactions);
    this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * Sends the job after the active transaction commits, or at once when none is active. A
   * rolled-back transaction sends nothing.
   *
   * @param jobId the publish job to send
   * @throws AppException with {@link ErrorCode#INTERNAL} when the send fails; the job is marked
   *     FAILED first
   */
  void publishAfterCommit(String jobId) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new SendOnCommit(jobId));
    } else {
      send(jobId);
    }
  }

  /**
   * Sends one job at the commit. Spring stops calling the other jobs' {@code afterCommit} once one
   * of them throws, so a job whose turn did not come sends in {@code afterCompletion} instead.
   * Spring logs what {@code afterCompletion} throws; {@link #send} has already marked that job
   * FAILED, and the caller gets the failure from the job whose {@code afterCommit} threw.
   */
  private final class SendOnCommit implements TransactionSynchronization {

    private final String jobId;
    private boolean sendAttempted;

    SendOnCommit(String jobId) {
      this.jobId = jobId;
    }

    @Override
    public void afterCommit() {
      sendAttempted = true;
      send(jobId);
    }

    @Override
    public void afterCompletion(int status) {
      if (status == STATUS_COMMITTED && !sendAttempted) {
        sendAttempted = true;
        send(jobId);
      }
    }
  }

  private void send(String jobId) {
    try {
      rabbit.convertAndSend(
          Queues.PUBLISH_EXCHANGE, Queues.PUBLISH_ROUTING_KEY, new PublishJob(jobId, 1));
    } catch (RuntimeException e) {
      LOG.error("Could not publish publish job {}", jobId, e);
      try {
        markFailed(jobId);
      } catch (RuntimeException markError) {
        LOG.error("Could not mark publish job {} failed", jobId, markError);
        e.addSuppressed(markError);
      }
      throw new AppException(ErrorCode.INTERNAL, QUEUE_FAILURE_MESSAGE, Map.of(), e);
    }
  }

  /**
   * Marks the job FAILED in its own transaction, through the finisher that owns terminal states.
   */
  private void markFailed(String jobId) {
    requiresNew.executeWithoutResult(status ->
        finisher.finish(jobId, PublishJobStatus.FAILED, null, null, ErrorCode.INTERNAL.name()));
  }
}
