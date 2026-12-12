package dev.emitkit.api.admin.health;

import com.rabbitmq.client.AMQP.Queue.DeclareOk;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads a queue's depth and consumer count with a passive declare, which never changes the queue.
 */
@Component
public class QueueStatsReader {

  private final RabbitTemplate rabbit;

  public QueueStatsReader(RabbitTemplate rabbit) {
    this.rabbit = rabbit;
  }

  /**
   * Passive declare of {@code name}. A missing queue closes the channel, which surfaces as an
   * {@link org.springframework.amqp.AmqpException}.
   */
  public QueueStats read(String name) {
    return rabbit.execute(channel -> {
      DeclareOk ok = channel.queueDeclarePassive(name);
      return new QueueStats(name, ok.getMessageCount(), ok.getConsumerCount());
    });
  }

  /** The counts of one queue at one moment. */
  public record QueueStats(String name, long messages, int consumers) {}
}
