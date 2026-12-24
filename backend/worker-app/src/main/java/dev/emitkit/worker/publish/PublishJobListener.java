package dev.emitkit.worker.publish;

import com.rabbitmq.client.Channel;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import java.io.IOException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/**
 * Acks each publish delivery once it is handled. A transient failure goes to the retry router
 * first. An unexpected failure is nacked with requeue after a pause, so the job is not lost.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
@ConditionalOnProperty(
    prefix = "emitkit.worker.listener",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
class PublishJobListener {

  private static final Logger LOG = LoggerFactory.getLogger(PublishJobListener.class);
  static final Duration REQUEUE_DELAY = Duration.ofSeconds(5);

  private final PublishJobRunner runner;
  private final PublishRetryRouter router;
  private final Duration requeueDelay;

  @Autowired
  PublishJobListener(PublishJobRunner runner, PublishRetryRouter router) {
    this(runner, router, REQUEUE_DELAY);
  }

  PublishJobListener(PublishJobRunner runner, PublishRetryRouter router, Duration requeueDelay) {
    this.runner = runner;
    this.router = router;
    this.requeueDelay = requeueDelay;
  }

  @RabbitListener(
      queues = Queues.PUBLISH_QUEUE,
      concurrency = "${emitkit.publish.sandbox.max-concurrent:2}")
  void onJob(
      PublishJob job,
      Channel channel,
      @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag,
      @Header(name = AmqpHeaders.REDELIVERED, required = false) Boolean redelivered)
      throws IOException {
    MDC.put("jobId", job.jobId());
    try {
      handle(job, channel, deliveryTag, Boolean.TRUE.equals(redelivered));
    } finally {
      MDC.remove("jobId");
    }
  }

  private void handle(PublishJob job, Channel channel, long deliveryTag, boolean redelivered)
      throws IOException {
    try {
      try {
        runner.run(job.jobId(), job.attempt(), redelivered);
      } catch (TransientException e) {
        LOG.warn(
            "publish job {} attempt {} failed transiently ({})",
            job.jobId(),
            job.attempt(),
            e.getClass().getSimpleName());
        router.route(job, e);
      }
      channel.basicAck(deliveryTag, false);
    } catch (RuntimeException e) {
      LOG.error(
          "publish job {} attempt {} could not be handled ({}); requeuing it",
          job.jobId(),
          job.attempt(),
          e.getClass().getSimpleName());
      pause();
      channel.basicNack(deliveryTag, false, true);
    }
  }

  private void pause() {
    try {
      Thread.sleep(requeueDelay.toMillis());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
