package dev.emitkit.worker.notify;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.messaging.NotificationDeliveryJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.NotificationEvent;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Turns each domain event on {@code notifications.dispatch} into delivery jobs: one per enabled
 * channel that a rule routes the event to, one for a test notification, or one direct job for an
 * event a {@link DirectNotificationHandler} supports. Every failure is logged and the message is
 * acked, so an event is dropped rather than requeued.
 */
@Component
@ConditionalOnProperty(
    prefix = "emitkit.worker.listener",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
class NotificationDispatcher {

  /** The listener container's id, so a test can stop and start it. */
  static final String LISTENER_ID = "notificationDispatcher";

  private static final Logger LOG = LoggerFactory.getLogger(NotificationDispatcher.class);

  private final List<DirectNotificationHandler> directHandlers;
  private final FeatureFlags flags;
  private final RuleMatcher matcher;
  private final RabbitTemplate rabbit;

  NotificationDispatcher(
      List<DirectNotificationHandler> directHandlers,
      FeatureFlags flags,
      RuleMatcher matcher,
      RabbitTemplate rabbit) {
    this.directHandlers = directHandlers;
    this.flags = flags;
    this.matcher = matcher;
    this.rabbit = rabbit;
  }

  // The body is the raw envelope, so the pass-through factory hands it over undecoded and the
  // envelope is parsed here. AUTO acks on return; every exception is caught below, so nothing is
  // requeued.
  @RabbitListener(
      id = LISTENER_ID,
      queues = Queues.NOTIFICATIONS_DISPATCH_QUEUE,
      containerFactory = NotificationListenerConfig.DISPATCH_FACTORY,
      ackMode = "AUTO",
      concurrency = "2")
  void onEvent(Message message) {
    String messageId = message.getMessageProperties().getMessageId();
    String json;
    DomainEvent event;
    try {
      json = new String(message.getBody(), UTF_8);
      event = DomainEventCodec.fromJson(json);
    } catch (IllegalArgumentException e) {
      // Neither the body nor the parser's message is logged: both can quote the payload.
      LOG.error("notification event rejected, malformed envelope, messageId={}", messageId);
      return;
    } catch (RuntimeException e) {
      // Anything else would escape the AUTO listener and be requeued forever.
      LOG.error(
          "notification event rejected, decode failed, messageId={}, exception={}",
          messageId,
          e.getClass().getName());
      return;
    }
    try {
      dispatch(json, event);
    } catch (RuntimeException e) {
      LOG.error(
          "notification dispatch failed, eventId={}, type={}, exception={}",
          event.id(),
          event.type(),
          e.getClass().getName());
    }
  }

  private void dispatch(String json, DomainEvent event) {
    // Direct events run before the flag check: a handler has its own flag.
    if (directHandlers.stream().anyMatch(handler -> handler.supports(event))) {
      publish(new NotificationDeliveryJob(json, null, 0));
      return;
    }
    if (!flags.isEnabled(FeatureFlag.NOTIFICATIONS, event.orgId())) {
      return;
    }
    if (event instanceof TestNotification test) {
      // A test goes to its own channel, enabled or not, and ignores rules.
      publish(new NotificationDeliveryJob(json, test.channelId(), 0));
      return;
    }
    Optional<NotificationEvent> mapped = matcher.notificationEventFor(event);
    if (mapped.isEmpty()) {
      return;
    }
    for (String channelId :
        matcher.enabledChannelIds(event.orgId(), mapped.get(), event.projectId())) {
      publishToChannel(json, event, channelId);
    }
  }

  /**
   * One channel's failed publish must not stop the others, so it is logged and the loop goes on.
   */
  private void publishToChannel(String json, DomainEvent event, String channelId) {
    try {
      publish(new NotificationDeliveryJob(json, channelId, 0));
    } catch (RuntimeException e) {
      LOG.error(
          "notification publish failed, eventId={}, type={}, channelId={}, exception={}",
          event.id(),
          event.type(),
          channelId,
          e.getClass().getName());
    }
  }

  private void publish(NotificationDeliveryJob job) {
    rabbit.convertAndSend("", Queues.NOTIFICATIONS_DELIVER_QUEUE, job);
  }
}
