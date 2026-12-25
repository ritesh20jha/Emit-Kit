package dev.emitkit.worker.publish;

import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.PublishJobFinisher;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishJobStatus;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Parks a transiently failed publish job for its next attempt. Once its attempts are spent, the job
 * is finished FAILED and sent to the dead-letter queue.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
class PublishRetryRouter {

  private static final Logger LOG = LoggerFactory.getLogger(PublishRetryRouter.class);
  static final String RETRIES_EXHAUSTED = "PUBLISH_RETRIES_EXHAUSTED";

  private final PublishJobRecordRepository jobs;
  private final PublishJobPlanner planner;
  private final PublishLogStore logs;
  private final PublishJobFinisher finisher;
  private final RabbitTemplate rabbit;

  PublishRetryRouter(
      PublishJobRecordRepository jobs,
      PublishJobPlanner planner,
      PublishLogStore logs,
      PublishJobFinisher finisher,
      RabbitTemplate rabbit) {
    this.jobs = jobs;
    this.planner = planner;
    this.logs = logs;
    this.finisher = finisher;
    this.rabbit = rabbit;
  }

  /** Routes {@code job}, whose delivery failed with {@code failure}. */
  void route(PublishJob job, TransientException failure) {
    int next = job.attempt() + 1;
    if (next > Queues.MAX_ATTEMPTS) {
      giveUp(job, failure);
      return;
    }
    rabbit.convertAndSend("", Queues.PUBLISH_RETRY_QUEUE, new PublishJob(job.jobId(), next));
  }

  /**
   * Finishes the job, then dead-letters it. A note that cannot be stored leaves the log empty, but
   * the job still finishes.
   */
  private void giveUp(PublishJob job, TransientException failure) {
    Optional<PublishJobRecord> row = jobs.findById(job.jobId());
    if (row.isEmpty() || row.get().getStatus().isTerminal()) {
      LOG.info("publish job {} is already settled or gone; not dead-lettering it", job.jobId());
      return;
    }
    String note =
        "publish gave up after " + Queues.MAX_ATTEMPTS + " attempts: " + failure.getMessage();
    finisher.finish(
        job.jobId(), PublishJobStatus.FAILED, null, storeNote(row.get(), note), RETRIES_EXHAUSTED);
    rabbit.convertAndSend("", Queues.PUBLISH_DLQ, job);
    LOG.warn("publish job {} gave up after {} attempts", job.jobId(), job.attempt());
  }

  /** The note's key, or null when the note cannot be stored. Cancellation still propagates. */
  private String storeNote(PublishJobRecord row, String note) {
    try {
      Optional<String> orgId = planner.orgIdOf(row.getTargetId());
      return orgId.isPresent() ? logs.store(orgId.get(), row.getId(), note) : null;
    } catch (CancellationException e) {
      throw e;
    } catch (RuntimeException e) {
      LOG.warn("the log of publish job {} could not be stored", row.getId());
      return null;
    }
  }
}
