package dev.emitkit.worker.messaging;

import dev.emitkit.common.messaging.Queues;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.amqp.core.AnonymousQueue;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Declares the topology the worker consumes from: the generation jobs with their retry and
 * dead-letter queues, the publish jobs with their retry and dead-letter queues, the notification
 * dispatch, deliver and retry queues, the control fanout, and the events exchange.
 */
@Configuration(proxyBeanMethods = false)
class RabbitTopologyConfig {

  /** Exclusive, auto-delete queue that receives every control message while the worker runs. */
  @Bean
  AnonymousQueue workerControlQueue() {
    return new AnonymousQueue();
  }

  @Bean
  Declarables rabbitTopology(WorkerProperties properties, AnonymousQueue workerControlQueue) {
    List<Duration> ttls = properties.retryTtls();
    if (ttls.size() != Queues.RETRY_QUEUES.size()) {
      throw new IllegalStateException(
          "emitkit.worker.retry-ttls needs " + Queues.RETRY_QUEUES.size() + " values");
    }

    DirectExchange jobsExchange = new DirectExchange(Queues.JOBS_EXCHANGE);
    Queue jobsQueue = QueueBuilder.durable(Queues.JOBS_QUEUE).build();
    FanoutExchange controlExchange = new FanoutExchange(Queues.CONTROL_EXCHANGE);

    List<Declarable> declarables = new ArrayList<>();
    declarables.add(jobsExchange);
    declarables.add(jobsQueue);
    declarables.add(BindingBuilder.bind(jobsQueue).to(jobsExchange).with(Queues.JOBS_ROUTING_KEY));
    declarables.add(QueueBuilder.durable(Queues.DLQ).build());
    declarables.add(controlExchange);
    // Must match the api-app declaration (EventsRabbitConfig); the worker only declares it.
    TopicExchange eventsExchange = new TopicExchange(Queues.EVENTS_EXCHANGE);
    declarables.add(eventsExchange);
    declarables.add(BindingBuilder.bind(workerControlQueue).to(controlExchange));
    addNotificationTopology(declarables, eventsExchange);

    DirectExchange publishExchange = new DirectExchange(Queues.PUBLISH_EXCHANGE);
    Queue publishJobsQueue = QueueBuilder.durable(Queues.PUBLISH_QUEUE).build();
    declarables.add(publishExchange);
    declarables.add(publishJobsQueue);
    declarables.add(
        BindingBuilder.bind(publishJobsQueue).to(publishExchange).with(Queues.PUBLISH_ROUTING_KEY));
    // A parked job dead-letters back to publish.jobs once its TTL expires.
    declarables.add(
        QueueBuilder.durable(Queues.PUBLISH_RETRY_QUEUE)
            .ttl((int) properties.publishRetryTtl().toMillis())
            .deadLetterExchange(Queues.PUBLISH_EXCHANGE)
            .deadLetterRoutingKey(Queues.PUBLISH_ROUTING_KEY)
            .build());
    declarables.add(QueueBuilder.durable(Queues.PUBLISH_DLQ).build());

    for (int i = 0; i < ttls.size(); i++) {
      declarables.add(
          QueueBuilder.durable(Queues.RETRY_QUEUES.get(i))
              .ttl((int) ttls.get(i).toMillis())
              .deadLetterExchange(Queues.JOBS_EXCHANGE)
              .deadLetterRoutingKey(Queues.JOBS_ROUTING_KEY)
              .build());
    }
    return new Declarables(declarables);
  }

  /**
   * Notification dispatch, deliver and retry queues. The dispatch queue takes every domain event; a
   * parked delivery waits in its retry queue, then dead-letters back to the deliver queue.
   */
  private static void addNotificationTopology(
      List<Declarable> declarables, TopicExchange eventsExchange) {
    Queue dispatchQueue = QueueBuilder.durable(Queues.NOTIFICATIONS_DISPATCH_QUEUE).build();
    declarables.add(dispatchQueue);
    declarables.add(BindingBuilder.bind(dispatchQueue).to(eventsExchange).with("#"));
    declarables.add(QueueBuilder.durable(Queues.NOTIFICATIONS_DELIVER_QUEUE).build());

    // TTLs in attempt order: 2 s, 10 s, 60 s. Fixed, not configuration.
    int[] retryTtlMillis = {2_000, 10_000, 60_000};
    for (int i = 0; i < Queues.NOTIFICATIONS_RETRY_QUEUES.size(); i++) {
      declarables.add(
          QueueBuilder.durable(Queues.NOTIFICATIONS_RETRY_QUEUES.get(i))
              .ttl(retryTtlMillis[i])
              .deadLetterExchange("")
              .deadLetterRoutingKey(Queues.NOTIFICATIONS_DELIVER_QUEUE)
              .build());
    }
  }

  /**
   * JSON for every message body. The shared message types are the only classes the worker will
   * deserialize from a {@code __TypeId__} header, so only their package is trusted.
   */
  @Bean
  MessageConverter jsonMessageConverter() {
    return new JacksonJsonMessageConverter(Queues.class.getPackageName());
  }
}
