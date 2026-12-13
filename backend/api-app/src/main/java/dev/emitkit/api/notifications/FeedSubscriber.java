package dev.emitkit.api.notifications;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

/**
 * Listens to a user's feed channel {@code feed:user:{userId}}. The payload says nothing the stream
 * needs, since every message means the feed changed, so the listener only signals.
 */
@Component
class FeedSubscriber {

  private final RedisMessageListenerContainer container = new RedisMessageListenerContainer();

  /**
   * One thread dispatches every message and only queues work. The container's default starts a
   * thread per message, so two changes for one user could be handled out of order.
   */
  private final ExecutorService dispatcher =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("feed-dispatch").factory());

  FeedSubscriber(RedisConnectionFactory connections) {
    container.setConnectionFactory(connections);
    container.setTaskExecutor(dispatcher);
  }

  @PostConstruct
  void start() throws Exception {
    container.afterPropertiesSet();
    container.start();
  }

  @PreDestroy
  void stop() throws Exception {
    container.stop();
    container.destroy();
    dispatcher.shutdownNow();
  }

  /**
   * Runs {@code onChange} for each change to the user's feed. The returned action removes the
   * listener, and the subscription with it.
   */
  Runnable subscribe(String userId, Runnable onChange) {
    ChannelTopic topic = new ChannelTopic(NotificationFeedConsumer.CHANNEL_PREFIX + userId);
    MessageListener listener = (message, pattern) -> onChange.run();
    container.addMessageListener(listener, topic);
    return () -> container.removeMessageListener(listener, topic);
  }
}
