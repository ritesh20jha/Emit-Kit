package dev.emitkit.worker.notify;

import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.messaging.NotificationDeliveryJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.NotificationChannel;
import dev.emitkit.domain.NotificationChannelKind;
import dev.emitkit.domain.NotificationChannelRepository;
import dev.emitkit.domain.NotificationMuteRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends one notification job from {@code notifications.deliver}: a channel job, or a direct job for
 * an event a {@link DirectNotificationHandler} supports. Every attempt takes its own claim, so a
 * redelivered job never sends twice (R16). A claim that cannot be taken drops the job. Anything
 * that fails before or during the send is retried until the job runs out of attempts. A permanent
 * failure, or a job out of attempts, is final at once: it is logged, and a channel job also records
 * its error in {@code last_error}. A direct job is only logged. A claim that cannot be taken, or a
 * retry that cannot be published, is also recorded for a channel job (R19), but is never retried.
 * Once a send has returned normally, nothing retries. The listener acks every job, so nothing is
 * requeued.
 */
@Component
@ConditionalOnProperty(
    prefix = "emitkit.worker.listener",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
class NotificationDeliverer {

  /** The listener container's id, so a test can stop and start it. */
  static final String LISTENER_ID = "notificationDeliverer";

  /**
   * A job's failed sends are retried while the count stays at this many or fewer: the first send
   * plus three retries is four sends in total.
   */
  static final int MAX_FAILED_SENDS = 3;

  private static final Logger LOG = LoggerFactory.getLogger(NotificationDeliverer.class);
  private static final Duration CLAIM_TTL = Duration.ofDays(1);
  private static final String DIRECT_CLAIM = "direct";
  private static final String TARGET_TABLE = "notification_channels";
  private static final String TARGET_COLUMN = "target_enc";

  private final Map<NotificationChannelKind, NotificationSender> senders;
  private final List<DirectNotificationHandler> directHandlers;
  private final FeatureFlags flags;
  private final NotificationChannelRepository channels;
  private final NotificationMuteRepository mutes;
  private final SecretCipher cipher;
  private final StringRedisTemplate redis;
  private final RabbitTemplate rabbit;
  private final TransactionTemplate tx;
  private final String webBaseUrl;

  NotificationDeliverer(
      List<DirectNotificationHandler> directHandlers,
      List<NotificationSender> senders,
      FeatureFlags flags,
      NotificationChannelRepository channels,
      NotificationMuteRepository mutes,
      SecretCipher cipher,
      StringRedisTemplate redis,
      RabbitTemplate rabbit,
      TransactionTemplate tx,
      @Value("${emitkit.web.base-url}") String webBaseUrl) {
    this.directHandlers = directHandlers;
    this.senders =
        senders.stream()
            .collect(Collectors.toUnmodifiableMap(NotificationSender::kind, sender -> sender));
    this.flags = flags;
    this.channels = channels;
    this.mutes = mutes;
    this.cipher = cipher;
    this.redis = redis;
    this.rabbit = rabbit;
    this.tx = tx;
    this.webBaseUrl = webBaseUrl;
  }

  // AUTO acks on return. Every path below returns normally, so nothing is requeued. The catch is a
  // last resort: an exception that escapes would be requeued and retried forever.
  @RabbitListener(
      id = LISTENER_ID,
      queues = Queues.NOTIFICATIONS_DELIVER_QUEUE,
      ackMode = "AUTO",
      concurrency = "2")
  void onJob(NotificationDeliveryJob job) {
    try {
      if (job.channelId() == null) {
        deliverDirect(job);
      } else {
        deliverToChannel(job);
      }
    } catch (RuntimeException e) {
      LOG.error("notification delivery dropped, exception={}", e.getClass().getName());
    }
  }

  private void deliverDirect(NotificationDeliveryJob job) {
    DomainEvent event = readEvent(job);
    if (event == null) {
      return;
    }
    if (!claim(job, event, DIRECT_CLAIM)) {
      return;
    }
    Optional<DirectNotificationHandler> handler;
    try {
      handler = directHandlers.stream().filter(candidate -> candidate.supports(event)).findFirst();
    } catch (RuntimeException e) {
      failed(job, event, e);
      return;
    }
    if (handler.isEmpty()) {
      LOG.warn(
          "no direct handler supports the event, eventId={}, type={}", event.id(), event.type());
      return;
    }
    try {
      handler.get().send(event);
    } catch (RuntimeException e) {
      failed(job, event, e);
    }
  }

  private void deliverToChannel(NotificationDeliveryJob job) {
    DomainEvent event = readEvent(job);
    if (event == null) {
      return;
    }
    if (!claim(job, event, job.channelId())) {
      return;
    }
    Send send;
    try {
      Optional<Send> prepared = prepare(job.channelId(), event);
      if (prepared.isEmpty()) {
        return;
      }
      send = prepared.get();
    } catch (RuntimeException e) {
      // Nothing was sent: the job is retried, or its error recorded once it runs out of attempts.
      failed(job, event, e);
      return;
    }
    try {
      send.sender().send(send.message(), send.target(), send.recipients());
    } catch (RuntimeException e) {
      failed(job, event, e);
      return;
    }
    // The send returned normally. Nothing below may cause a retry.
    clearChannelError(job.channelId(), event);
  }

  /**
   * Everything that must hold before a send: the channel, its org, its state, the flag, the sender,
   * the decrypted target and, for EMAIL, the recipients who have not muted the project. Empty means
   * nothing should be sent, and the job is acked.
   */
  private Optional<Send> prepare(String channelId, DomainEvent event) {
    Optional<NotificationChannel> found = channels.findById(channelId);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    NotificationChannel channel = found.get();
    // A test notification goes to its channel even when the channel is disabled (NTF-03 contract).
    boolean test = event instanceof TestNotification;
    if (!channel.getOrgId().equals(event.orgId()) || (!channel.isEnabled() && !test)) {
      return Optional.empty();
    }
    if (!flags.isEnabled(FeatureFlag.NOTIFICATIONS, event.orgId())) {
      return Optional.empty();
    }
    NotificationSender sender = senders.get(channel.getKind());
    if (sender == null) {
      LOG.warn(
          "no sender for the channel kind, channelId={}, kind={}", channelId, channel.getKind());
      return Optional.empty();
    }
    String target =
        cipher.decrypt(
            channel.getTargetEnc(), new SecretContext(TARGET_TABLE, TARGET_COLUMN, channelId));
    List<String> recipients = List.of();
    if (channel.getKind() == NotificationChannelKind.EMAIL) {
      recipients = emailRecipients(target, event);
      if (recipients.isEmpty()) {
        return Optional.empty();
      }
    }
    return Optional.of(
        new Send(sender, NotificationContent.of(event, webBaseUrl), target, recipients));
  }

  /**
   * The target's addresses without those of users who muted the event's project. The muted check is
   * case-insensitive; the addresses that remain keep their original case.
   */
  private List<String> emailRecipients(String target, DomainEvent event) {
    List<String> recipients =
        Arrays.stream(target.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    String projectId = event.projectId();
    if (projectId == null || recipients.isEmpty()) {
      return recipients;
    }
    List<String> lowered =
        recipients.stream().map(r -> r.toLowerCase(Locale.ROOT)).distinct().toList();
    Set<String> muted = new HashSet<>(mutes.findMutedEmails(projectId, lowered));
    return recipients.stream()
        .filter(recipient -> !muted.contains(recipient.toLowerCase(Locale.ROOT)))
        .toList();
  }

  /**
   * Decides what a failed attempt does. Permanent failures, and a job past its last retry, end
   * here. Any other failure is parked on the next retry queue. This runs only when no send has
   * returned normally.
   */
  private void failed(NotificationDeliveryJob job, DomainEvent event, RuntimeException failure) {
    boolean last =
        failure instanceof PermanentSendException || job.failedAttempts() + 1 > MAX_FAILED_SENDS;
    if (last) {
      finish(job, event, failure);
    } else {
      retry(job, event, failure);
    }
  }

  private void finish(NotificationDeliveryJob job, DomainEvent event, RuntimeException failure) {
    if (job.channelId() == null) {
      LOG.warn(
          "direct notification dropped, eventId={}, type={}, exception={}",
          event.id(),
          event.type(),
          failure.getClass().getName());
      return;
    }
    LOG.warn(
        "notification failed, eventId={}, type={}, channelId={}, exception={}",
        event.id(),
        event.type(),
        job.channelId(),
        failure.getClass().getName());
    recordChannelError(job.channelId(), errorText(failure), event);
  }

  private void retry(NotificationDeliveryJob job, DomainEvent event, RuntimeException failure) {
    String queue = Queues.NOTIFICATIONS_RETRY_QUEUES.get(job.failedAttempts());
    NotificationDeliveryJob next =
        new NotificationDeliveryJob(job.eventJson(), job.channelId(), job.failedAttempts() + 1);
    LOG.warn(
        "notification send failed, retrying, eventId={}, type={}, failedAttempts={}, exception={}",
        event.id(),
        event.type(),
        next.failedAttempts(),
        failure.getClass().getName());
    try {
      rabbit.convertAndSend("", queue, next);
    } catch (RuntimeException e) {
      // Acked anyway: a failed publish must not requeue the original job. The loss is recorded on
      // the channel (R19), but the job is not retried.
      LOG.error(
          "notification retry not scheduled, eventId={}, type={}, exception={}",
          event.id(),
          event.type(),
          e.getClass().getName());
      if (job.channelId() != null) {
        recordChannelError(
            job.channelId(), "retry not scheduled: " + e.getClass().getSimpleName(), event);
      }
    }
  }

  /**
   * Takes the claim for one attempt of a job. The key names the event and either the channel or the
   * direct job. Attempt 0 has no suffix; attempt n above 0 ends with {@code :n} (R16), so each
   * retry is claimed on its own. A claim already held is a redelivery, and the job is dropped
   * quietly. A claim that cannot be taken at all is logged and dropped too: retrying it could send
   * twice. A channel job also records that in {@code last_error} (R19), without retrying.
   */
  private boolean claim(NotificationDeliveryJob job, DomainEvent event, String name) {
    int failedAttempts = job.failedAttempts();
    String attempt = failedAttempts == 0 ? "" : ":" + failedAttempts;
    String key = "emitkit:notif:claim:" + event.id() + ":" + name + attempt;
    try {
      Boolean taken = redis.opsForValue().setIfAbsent(key, "1", CLAIM_TTL);
      if (Boolean.TRUE.equals(taken)) {
        return true;
      }
      LOG.debug("notification already claimed, eventId={}, type={}", event.id(), event.type());
      return false;
    } catch (RuntimeException e) {
      LOG.error(
          "notification claim failed, eventId={}, type={}, exception={}",
          event.id(),
          event.type(),
          e.getClass().getName());
      if (job.channelId() != null) {
        recordChannelError(
            job.channelId(), "claim unavailable: " + e.getClass().getSimpleName(), event);
      }
      return false;
    }
  }

  /** Records a failed channel delivery in a short transaction, with a row lock. */
  private void recordChannelError(String channelId, String text, DomainEvent event) {
    try {
      tx.executeWithoutResult(status ->
          channels
              .findByIdForUpdate(channelId)
              .ifPresent(channel -> channel.recordError(text, Instant.now())));
    } catch (RuntimeException e) {
      LOG.error(
          "notification error not recorded, eventId={}, type={}, channelId={}, exception={}",
          event.id(),
          event.type(),
          channelId,
          e.getClass().getName());
    }
  }

  /** Clears an earlier error once a send succeeds. A failure here is logged and acked. */
  private void clearChannelError(String channelId, DomainEvent event) {
    try {
      tx.executeWithoutResult(status ->
          channels
              .findByIdForUpdate(channelId)
              .filter(channel -> channel.getLastError() != null)
              .ifPresent(NotificationChannel::clearError));
    } catch (RuntimeException e) {
      LOG.error(
          "notification error not cleared, eventId={}, type={}, channelId={}, exception={}",
          event.id(),
          event.type(),
          channelId,
          e.getClass().getName());
    }
  }

  /**
   * The text stored in {@code last_error}: the class name, and for the two send exceptions their
   * message too, with URLs redacted. Any other exception stores its class name only, since its
   * message can quote a secret. The length cap is applied by {@code
   * NotificationChannel.recordError}.
   */
  static String errorText(RuntimeException failure) {
    String text = failure.getClass().getSimpleName();
    boolean ownMessage =
        failure instanceof TransientSendException || failure instanceof PermanentSendException;
    if (ownMessage && failure.getMessage() != null) {
      text = text + ": " + failure.getMessage();
    }
    return text.replaceAll("https?://\\S+", "[redacted]");
  }

  /**
   * Decodes the envelope. An unreadable one is logged by class only, since the parser's message can
   * quote the payload, and returns null: the job is acked and dropped.
   */
  private static @Nullable DomainEvent readEvent(NotificationDeliveryJob job) {
    try {
      return DomainEventCodec.fromJson(job.eventJson());
    } catch (RuntimeException e) {
      LOG.warn(
          "notification job unreadable, channelId={}, exception={}",
          job.channelId(),
          e.getClass().getName());
      return null;
    }
  }

  /** What a channel send needs once the checks have passed. Never logged: it holds the target. */
  private record Send(
      NotificationSender sender,
      NotificationMessage message,
      String target,
      List<String> recipients) {}
}
