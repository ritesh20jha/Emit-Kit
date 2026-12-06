package dev.emitkit.api.events;

import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.OutboxEvent;
import dev.emitkit.domain.OutboxEventRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends unpublished outbox rows to {@code emitkit.events} with publisher confirms (NTF-01). Tests
 * set {@code emitkit.outbox.relay.enabled=false} so the scheduler does not race their manual ticks.
 */
@Component
@ConditionalOnProperty(
    name = "emitkit.outbox.relay.enabled",
    havingValue = "true",
    matchIfMissing = true)
class OutboxRelay {

  private static final Logger LOG = LoggerFactory.getLogger(OutboxRelay.class);
  private static final int BATCH_SIZE = 100;
  private static final Duration RETENTION = Duration.ofDays(7);

  private final OutboxEventRepository outbox;
  private final RabbitTemplate rabbit;
  private final TransactionTemplate txTemplate;

  OutboxRelay(OutboxEventRepository outbox, RabbitTemplate rabbit, TransactionTemplate txTemplate) {
    this.outbox = outbox;
    this.rabbit = rabbit;
    this.txTemplate = txTemplate;
  }

  /**
   * Relays one batch. Rows are locked with {@code SKIP LOCKED}, so several api instances can run
   * this at once. On the first failed send the batch stops and the failure is recorded; the rows
   * already confirmed still commit. Delivery is at least once, and consumers dedupe on the id.
   */
  @Scheduled(fixedDelay = 1000)
  void relay() {
    txTemplate.executeWithoutResult(status -> {
      for (OutboxEvent row : outbox.lockUnpublished(BATCH_SIZE)) {
        try {
          Message message = toMessage(row);
          rabbit.invoke(t -> {
            t.send(Queues.EVENTS_EXCHANGE, row.getType(), message);
            t.waitForConfirmsOrDie(5_000);
            return null;
          });
          row.markPublished(Instant.now());
        } catch (RuntimeException e) {
          row.recordFailedAttempt();
          // Id and type only: the payload is never logged. The stack trace goes to DEBUG so a
          // failing broker does not log one per tick.
          LOG.warn(
              "outbox relay stopped: event {} ({}): {}", row.getId(), row.getType(), e.toString());
          LOG.debug("outbox relay failure detail", e);
          return;
        }
      }
    });
  }

  /** Deletes published rows older than seven days. Unpublished rows are never removed. */
  @Scheduled(cron = "0 15 * * * *", zone = "UTC")
  void purge() {
    txTemplate.executeWithoutResult(
        status -> outbox.deletePublishedBefore(Instant.now().minus(RETENTION)));
  }

  private static Message toMessage(OutboxEvent row) {
    return MessageBuilder.withBody(row.getPayload().getBytes(StandardCharsets.UTF_8))
        .setContentType(MessageProperties.CONTENT_TYPE_JSON)
        .setMessageId(row.getId())
        .setType(row.getType())
        .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
        .build();
  }
}
