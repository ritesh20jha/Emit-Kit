package dev.emitkit.api.events;

import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.RunEvents;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Declares the domain events exchange and registers the outbox publisher, which is not
 * component-scanned. The exchange must stay identical to the worker's declaration.
 */
@Configuration(proxyBeanMethods = false)
@Import({DomainEventPublisher.class, RunEvents.class})
class EventsRabbitConfig {

  /** The durable topic exchange that carries domain events. */
  @Bean
  Declarables eventsTopology() {
    return new Declarables(new TopicExchange(Queues.EVENTS_EXCHANGE));
  }
}
