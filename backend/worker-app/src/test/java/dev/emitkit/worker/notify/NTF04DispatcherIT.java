package dev.emitkit.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.common.messaging.NotificationDeliveryJob;
import dev.emitkit.common.messaging.Queues;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * NTF-04 against real PostgreSQL, RabbitMQ and Redis. Later tasks add the dispatcher, deliverer and
 * sender tests here; the listeners stay off so each test reads the queues it asserts on.
 */
// runc: the sandbox startup check must not need a sandbox daemon.
@SpringBootTest(
    properties = {
      "emitkit.worker.listener.enabled=false",
      "emitkit.worker.retry-ttls=200ms,200ms,200ms",
      "emitkit.vault.cipher=local",
      "emitkit.sandbox.runtime=runc",
      "spring.flyway.enabled=true"
    })
@ActiveProfiles("test")
@Testcontainers
class NTF04DispatcherIT {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.6-alpine");

  @Container @ServiceConnection
  static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

  @Container
  @ServiceConnection(name = "redis")
  static GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.10.3-alpine")).withExposedPorts(6379);

  @Autowired private RabbitTemplate rabbitTemplate;

  @Test
  void topology_declaresDispatchBoundToEventsWithHash() {
    // An arbitrary routing key must still reach the dispatch queue: the binding is "#".
    byte[] body = "{\"type\":\"Anything\"}".getBytes(StandardCharsets.UTF_8);
    rabbitTemplate.send(
        Queues.EVENTS_EXCHANGE, "some.unrelated.key", new Message(body, new MessageProperties()));

    Message received = rabbitTemplate.receive(Queues.NOTIFICATIONS_DISPATCH_QUEUE, 5000);

    assertThat(received).isNotNull();
    assertThat(received.getBody()).isEqualTo(body);
  }

  @Test
  void topology_retryQueuesHaveTtlAndDefaultDeadLetter() {
    Map<String, Integer> expectedTtls =
        Map.of(
            "notifications.retry.2s", 2_000,
            "notifications.retry.10s", 10_000,
            "notifications.retry.60s", 60_000);
    assertThat(Queues.NOTIFICATIONS_RETRY_QUEUES)
        .containsExactlyInAnyOrderElementsOf(expectedTtls.keySet());

    for (Map.Entry<String, Integer> entry : expectedTtls.entrySet()) {
      // Passive first, so a missing queue fails rather than being created here. The typed
      // redeclare of an existing queue fails with PRECONDITION_FAILED when any argument differs,
      // so this throws if the TTL, dead-letter exchange or routing key is wrong.
      Map<String, Object> args =
          Map.of(
              "x-message-ttl",
              entry.getValue(),
              "x-dead-letter-exchange",
              "",
              "x-dead-letter-routing-key",
              Queues.NOTIFICATIONS_DELIVER_QUEUE);
      rabbitTemplate.execute(channel -> {
        channel.queueDeclarePassive(entry.getKey());
        channel.queueDeclare(entry.getKey(), true, false, false, args);
        return null;
      });
    }
  }

  @Test
  void deliveryJob_roundTripsThroughWorkerConverter() {
    NotificationDeliveryJob channelJob =
        new NotificationDeliveryJob("{\"type\":\"RunFinished\"}", "channel-1", 2);
    NotificationDeliveryJob directJob =
        new NotificationDeliveryJob("{\"type\":\"InviteCreated\"}", null, 0);

    rabbitTemplate.convertAndSend(Queues.NOTIFICATIONS_DELIVER_QUEUE, channelJob);
    rabbitTemplate.convertAndSend(Queues.NOTIFICATIONS_DELIVER_QUEUE, directJob);

    assertThat(rabbitTemplate.receiveAndConvert(Queues.NOTIFICATIONS_DELIVER_QUEUE, 5000))
        .isEqualTo(channelJob);
    assertThat(rabbitTemplate.receiveAndConvert(Queues.NOTIFICATIONS_DELIVER_QUEUE, 5000))
        .isEqualTo(directJob);
  }
}
