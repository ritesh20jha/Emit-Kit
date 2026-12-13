package dev.emitkit.api.notifications;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns domain events from {@code emitkit.events} into feed rows, one per recipient, and tells each
 * recipient that gained a row over Redis. A message that cannot be handled is rejected without
 * requeue, so it lands on the dead-letter queue instead of looping. Tests set {@code
 * emitkit.feed.consumer.enabled=false} so no bean connects to a broker unless a test opts in.
 */
@Component
@ConditionalOnProperty(
    name = "emitkit.feed.consumer.enabled",
    havingValue = "true",
    matchIfMissing = true)
class NotificationFeedConsumer {

  private static final Logger LOG = LoggerFactory.getLogger(NotificationFeedConsumer.class);

  /** The channel the SSE stream listens on, per user: {@code feed:user:{userId}}. */
  static final String CHANNEL_PREFIX = "feed:user:";

  static final String CHANGED = "changed";

  private final FeatureFlags flags;
  private final OrgMemberRepository members;
  private final NotificationFeedService feed;
  private final TransactionTemplate transactions;
  private final StringRedisTemplate redis;

  NotificationFeedConsumer(
      FeatureFlags flags,
      OrgMemberRepository members,
      NotificationFeedService feed,
      TransactionTemplate transactions,
      StringRedisTemplate redis) {
    this.flags = flags;
    this.members = members;
    this.feed = feed;
    this.transactions = transactions;
    this.redis = redis;
  }

  // The container factory passes the message through, so the envelope is decoded only here. One
  // consumer keeps delivery in order, which the tests rely on.
  @RabbitListener(
      queues = NotificationFeedTopology.QUEUE,
      containerFactory = NotificationFeedTopology.LISTENER_FACTORY,
      concurrency = "1",
      ackMode = "AUTO")
  void onEvent(Message message) {
    String messageId = message.getMessageProperties().getMessageId();
    DomainEvent event;
    try {
      event = DomainEventCodec.fromJson(new String(message.getBody(), UTF_8));
    } catch (IllegalArgumentException e) {
      // The body is never logged: it may hold data we do not want in logs.
      LOG.error("feed event rejected, malformed envelope, messageId={}", messageId);
      // No cause: Spring logs the cause chain, and the parser's message quotes the body.
      throw new AmqpRejectAndDontRequeueException("malformed feed event");
    }

    List<String> notified;
    try {
      notified = write(event);
    } catch (RuntimeException e) {
      LOG.error(
          "feed write failed, messageId={}, type={}: {}", messageId, event.type(), e.toString());
      throw new AmqpRejectAndDontRequeueException("feed write failed", e);
    }
    // The transaction has committed, so each recipient now sees its row.
    notified.forEach(this::publishChanged);
  }

  /**
   * Writes the event's rows. Returns the users who gained a row. Empty when the flag is off for the
   * event's organization or the event has no feed content.
   */
  private List<String> write(DomainEvent event) {
    if (!flags.isEnabled(FeatureFlag.IN_APP_FEED, event.orgId())) {
      return List.of();
    }
    Optional<FeedContent> content = FeedContent.of(event);
    if (content.isEmpty()) {
      return List.of();
    }
    FeedContent row = content.get();
    return transactions.execute(status -> {
      List<String> written = new ArrayList<>();
      for (OrgMember member : members.findByOrgId(event.orgId())) {
        if (!row.audience().admits(member.getRole())) {
          continue;
        }
        if (feed.insertIfAbsent(
            member.getUserId(),
            event.orgId(),
            row.event(),
            event.id(),
            row.title(),
            row.body(),
            row.link())) {
          written.add(member.getUserId());
        }
      }
      return written;
    });
  }

  /** A Redis outage costs the live update, not the row, so it is logged and not rethrown. */
  private void publishChanged(String userId) {
    try {
      redis.convertAndSend(CHANNEL_PREFIX + userId, CHANGED);
    } catch (RuntimeException e) {
      LOG.warn("feed change not published, userId={}: {}", userId, e.toString());
    }
  }
}
