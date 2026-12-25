package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

// runc: the sandbox startup check must not need a sandbox daemon.
@SpringBootTest(
    properties = {
      "emitkit.worker.listener.enabled=false",
      "emitkit.worker.retry-ttls=200ms,200ms,200ms",
      "emitkit.worker.publish-retry-ttl=500ms",
      "emitkit.vault.cipher=local",
      "emitkit.sandbox.runtime=runc",
      "spring.flyway.enabled=true"
    })
@ActiveProfiles("test")
@Testcontainers
class PublishTopologyIT {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.6-alpine");

  @Container @ServiceConnection
  static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

  @Autowired private RabbitTemplate rabbitTemplate;

  @Test
  void publishTopology_declaredWithRetryAndDlq() {
    // A typed declare fails with PRECONDITION_FAILED unless the queue has exactly these arguments.
    rabbitTemplate.execute(channel -> {
      channel.queueDeclarePassive(Queues.PUBLISH_DLQ);
      channel.queueDeclarePassive(Queues.PUBLISH_RETRY_QUEUE);
      channel.queueDeclare(
          Queues.PUBLISH_RETRY_QUEUE,
          true,
          false,
          false,
          Map.of(
              "x-message-ttl", 500,
              "x-dead-letter-exchange", Queues.PUBLISH_EXCHANGE,
              "x-dead-letter-routing-key", Queues.PUBLISH_ROUTING_KEY));
      return null;
    });
    rabbitTemplate.convertAndSend(
        Queues.PUBLISH_EXCHANGE, Queues.PUBLISH_ROUTING_KEY, new PublishJob("j1", 1));

    assertThat(rabbitTemplate.receiveAndConvert(Queues.PUBLISH_QUEUE, 5000))
        .isEqualTo(new PublishJob("j1", 1));
  }

  @Test
  void retriedJob_returnsToJobsQueueAfterTtl() {
    rabbitTemplate.convertAndSend("", Queues.PUBLISH_RETRY_QUEUE, new PublishJob("j2", 2));

    assertThat(rabbitTemplate.receiveAndConvert(Queues.PUBLISH_QUEUE, 100)).isNull();
    assertThat(rabbitTemplate.receiveAndConvert(Queues.PUBLISH_QUEUE, 5000))
        .isEqualTo(new PublishJob("j2", 2));
  }
}
