package dev.emitkit.worker.notify;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.amqp.autoconfigure.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The container factory for {@code notifications.dispatch}. It keeps Boot's settings and swaps the
 * context's JSON converter for a pass-through one. The JSON converter parses the body before the
 * listener runs, so a bad envelope would be logged by the framework with its body in the message.
 */
@Configuration(proxyBeanMethods = false)
class NotificationListenerConfig {

  /** Bean name of the dispatch container factory, used by the dispatcher's listener annotation. */
  static final String DISPATCH_FACTORY = "notificationDispatchListenerFactory";

  @Bean(DISPATCH_FACTORY)
  SimpleRabbitListenerContainerFactory notificationDispatchListenerFactory(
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
      throw new UnsupportedOperationException("the dispatcher does not send messages");
    }

    @Override
    public Object fromMessage(Message message) {
      return message;
    }
  }
}
