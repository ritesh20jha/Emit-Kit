package dev.emitkit.api.publishing;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.PublishJobFinisher;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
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
 * Sends a publish job after its creating transaction commits. Jobs created in one transaction each
 * send after the commit, and one failed send does not stop the others.
 *
 * <p>Two paths share the send. A job inserted by the call marks itself FAILED when its send fails
 * and it is still QUEUED, so it is not left QUEUED with no message behind it. A job that already
 * existed and is re-sent leaves its row alone when the send fails: its first message may still be
 * queued, or the worker may already have claimed it, so FAILED could drop a healthy job.
 */
@Component
class PublishJobPublisher {

  private static final String QUEUE_FAILURE_MESSAGE = "Could not queue publish job";

  private static final Logger LOG = LoggerFactory.getLogger(PublishJobPublisher.class);

  private final RabbitTemplate rabbit;
  private final PublishJobFinisher finisher;
  private final PublishJobRecordRepository jobs;
  private final TransactionTemplate requiresNew;

  PublishJobPublisher(
      RabbitTemplate rabbit,
      PublishJobFinisher finisher,
      PublishJobRecordRepository jobs,
      PlatformTransactionManager transactions) {
    this.rabbit = rabbit;
    this.finisher = finisher;
    this.jobs = jobs;
    this.requiresNew = new TransactionTemplate(transactions);
    this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * Sends a job this call inserted, after the active transaction commits, or at once when none is
   * active. A failed send marks the job FAILED if it is still QUEUED, and throws INTERNAL. A
   * rolled-back transaction sends nothing.
   *
   * @param jobId the publish job to send
   * @throws AppException with {@link ErrorCode#INTERNAL} when the send fails; the job is marked
   *     FAILED first, if it is still QUEUED
   */
  void publishAfterCommit(String jobId) {
    schedule(jobId, true);
  }

  /**
   * Re-sends a job that already exists and is QUEUED, after the active transaction commits. A
   * failed send logs and throws INTERNAL, and leaves the job as it is: see the class comment.
   *
   * @param jobId the existing publish job to send again
   * @throws AppException with {@link ErrorCode#INTERNAL} when the send fails
   */
  void resendAfterCommit(String jobId) {
    schedule(jobId, false);
  }

  private void schedule(String jobId, boolean markFailedOnError) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new SendOnCommit(jobId, markFailedOnError));
    } else {
      send(jobId, markFailedOnError);
    }
  }

  /**
   * Sends one job at the commit. Spring stops calling the other jobs' {@code afterCommit} once one
   * of them throws, so a job whose turn did not come sends in {@code afterCompletion} instead.
   * Spring logs what {@code afterCompletion} throws; {@link #send} has already dealt with that
   * job's failure, and the caller gets the failure from the job whose {@code afterCommit} threw.
   */
  private final class SendOnCommit implements TransactionSynchronization {

    private final String jobId;
    private final boolean markFailedOnError;
    private boolean sendAttempted;

    SendOnCommit(String jobId, boolean markFailedOnError) {
      this.jobId = jobId;
      this.markFailedOnError = markFailedOnError;
    }

    @Override
    public void afterCommit() {
      sendAttempted = true;
      send(jobId, markFailedOnError);
    }

    @Override
    public void afterCompletion(int status) {
      if (status == STATUS_COMMITTED && !sendAttempted) {
        sendAttempted = true;
        send(jobId, markFailedOnError);
      }
    }
  }

  /**
   * Sends one message. On failure, a new job is marked FAILED in its own transaction first, if it
   * is still QUEUED, and the error is rethrown as INTERNAL either way.
   */
  private void send(String jobId, boolean markFailedOnError) {
    try {
      rabbit.convertAndSend(
          Queues.PUBLISH_EXCHANGE, Queues.PUBLISH_ROUTING_KEY, new PublishJob(jobId, 1));
    } catch (RuntimeException e) {
      LOG.error("Could not publish publish job {}", jobId, e);
      if (markFailedOnError) {
        try {
          markFailed(jobId);
        } catch (RuntimeException markError) {
          LOG.error("Could not mark publish job {} failed", jobId, markError);
          e.addSuppressed(markError);
        }
      }
      throw new AppException(ErrorCode.INTERNAL, QUEUE_FAILURE_MESSAGE, Map.of(), e);
    }
  }

  /**
   * Marks the job FAILED in its own transaction, through the finisher that owns terminal states.
   * The row is locked first, and the job is marked only while it is still QUEUED. A worker may
   * already have claimed it, and a RUNNING job must end on its own outcome.
   */
  private void markFailed(String jobId) {
    requiresNew.executeWithoutResult(status -> {
      PublishJobRecord job = jobs.findByIdForUpdate(jobId).orElse(null);
      if (job == null || job.getStatus() != PublishJobStatus.QUEUED) {
        LOG.info("publish job {} is no longer queued; leaving it as it is", jobId);
        return;
      }
      finisher.finish(jobId, PublishJobStatus.FAILED, null, null, ErrorCode.INTERNAL.name());
    });
  }
}
