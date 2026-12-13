package dev.emitkit.api.notifications;

import dev.emitkit.common.messaging.Queues;
import java.util.ArrayList;
import java.util.List;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.amqp.autoconfigure.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Declares the feed queue, its dead-letter queue and the bindings from the domain events exchange,
 * and the listener container factory the feed consumer uses. The exchange is declared with the same
 * settings as {@code EventsRabbitConfig}, so either declaration may run first.
 */
@Configuration(proxyBeanMethods = false)
class NotificationFeedTopology {

  /** The queue the feed consumer reads. */
  static final String QUEUE = "notifications.feed";

  /** Where rejected messages go: a malformed envelope, or a failed write. */
  static final String DLQ = "notifications.feed.dlq";

  /** The container factory for the feed consumer, which decodes the envelope itself. */
  static final String LISTENER_FACTORY = "notificationFeedListenerFactory";

  /** The event types the feed is built from. Other events have no feed row. */
  static final List<String> BOUND_EVENT_TYPES =
      List.of("RunFinished", "ApprovalRequested", "PrOpened", "ReleaseTagged", "PublishFinished");

  @Bean
  Declarables feedTopology() {
    TopicExchange events = new TopicExchange(Queues.EVENTS_EXCHANGE);
    Queue queue =
        QueueBuilder.durable(QUEUE).deadLetterExchange("").deadLetterRoutingKey(DLQ).build();
    Queue dlq = QueueBuilder.durable(DLQ).build();

    List<Declarable> declarables = new ArrayList<>(List.of(events, queue, dlq));
    for (String type : BOUND_EVENT_TYPES) {
      declarables.add(BindingBuilder.bind(queue).to(events).with(type));
    }
    return new Declarables(declarables);
  }

  /**
   * Builds the feed's listener containers on Boot's settings, with the pass-through converter in
   * place of the context's JSON converter. The JSON converter parses the body before the listener
   * runs, so a malformed envelope would be logged by the framework with its body in it.
   */
  @Bean(LISTENER_FACTORY)
  SimpleRabbitListenerContainerFactory notificationFeedListenerFactory(
      SimpleRabbitListenerContainerFactoryConfigurer configurer,
      ConnectionFactory connectionFactory) {
    SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
    configurer.configure(factory, connectionFactory);
    factory.setMessageConverter(new PassThroughConverter());
    return factory;
  }

  /** Hands the listener the message as received. It never sends, and it never parses. */
  static final class PassThroughConverter implements MessageConverter {

    @Override
    public Message toMessage(Object object, MessageProperties messageProperties) {
      throw new UnsupportedOperationException("the feed consumer does not send messages");
    }

    @Override
    public Object fromMessage(Message message) {
      return message;
    }
  }
}
