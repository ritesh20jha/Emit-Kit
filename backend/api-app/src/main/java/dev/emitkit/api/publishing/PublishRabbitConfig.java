package dev.emitkit.api.publishing;

import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.PublishJobFinisher;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Declares the publish exchange and queue that the API sends jobs to, and registers the finisher
 * that marks a job that could not be sent. The declaration must stay identical to the worker's, or
 * a send on a fresh broker is lost. The worker also declares the retry and dead-letter queues.
 */
@Configuration(proxyBeanMethods = false)
@Import(PublishJobFinisher.class)
class PublishRabbitConfig {

  /** The publish exchange, its queue and the binding. Must stay identical to the worker's. */
  @Bean
  Declarables publishTopology() {
    DirectExchange exchange = new DirectExchange(Queues.PUBLISH_EXCHANGE);
    Queue queue = QueueBuilder.durable(Queues.PUBLISH_QUEUE).build();
    return new Declarables(
        exchange, queue, BindingBuilder.bind(queue).to(exchange).with(Queues.PUBLISH_ROUTING_KEY));
  }
}
