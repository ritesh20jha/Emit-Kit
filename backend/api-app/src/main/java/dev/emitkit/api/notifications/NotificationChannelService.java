package dev.emitkit.api.notifications;

import dev.emitkit.api.audit.Audited;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.NotificationChannel;
import dev.emitkit.domain.NotificationChannelRepository;
import dev.emitkit.domain.OrganizationRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Notification channels of an org. The target is validated and normalised before it is stored,
 * encrypted against the row's id, and answered only in its masked form. Every write is audited with
 * the operation and the field names, never the target.
 *
 * <p>The controller checks {@code MEMBER_ROLE_EDIT} before any method here runs. Each method that
 * takes a channel id loads it through its org, so a foreign id reads as not found.
 */
@Service
public class NotificationChannelService {

  private static final String TABLE = "notification_channels";
  private static final String COLUMN = "target_enc";
  private static final String NOT_FOUND_DETAIL = "notification channel not found";
  private static final String BLANK_NAME = "name must not be blank";

  private final NotificationChannelRepository channels;
  private final OrganizationRepository organizations;
  private final DomainEventPublisher events;
  private final SecretCipher cipher;

  public NotificationChannelService(
      NotificationChannelRepository channels,
      OrganizationRepository organizations,
      DomainEventPublisher events,
      SecretCipher cipher) {
    this.channels = channels;
    this.organizations = organizations;
    this.events = events;
    this.cipher = cipher;
  }

  /** The org's channels, oldest first. */
  public List<ChannelResponse> list(String orgId) {
    return channels.findByOrgIdOrderByCreatedAtAsc(orgId).stream().map(this::respond).toList();
  }

  /**
   * Creates a channel. The id is chosen before the first write, so the target is encrypted against
   * the row it will sit in.
   *
   * @throws AppException VALIDATION_FAILED for a bad target, naming no value
   */
  @Transactional
  @Audited(
      action = "notification.channel_update",
      targetType = "notification_channel",
      target = "#result.id()",
      org = "#orgId",
      metadata = "{op: 'create', kind: #request.kind().name()}")
  public ChannelResponse create(String orgId, ChannelRequest request, String userId) {
    String target = NotificationTargets.normalise(request.kind(), request.target());
    String id = Ids.newUlid();
    NotificationChannel channel =
        new NotificationChannel(
            id,
            orgId,
            request.kind(),
            request.name(),
            encrypt(target, id),
            request.enabled() == null || request.enabled(),
            userId);
    return respond(channels.save(channel));
  }

  /**
   * Updates the fields the body sets. The kind cannot change. A new target is validated for the
   * channel's kind before anything is written.
   *
   * @throws AppException NOT_FOUND for a channel of another org; VALIDATION_FAILED for a blank name
   *     or a bad target
   */
  @Transactional
  @Audited(
      action = "notification.channel_update",
      targetType = "notification_channel",
      target = "#cid",
      org = "#orgId",
      metadata = "{op: 'update', changedFields: #request.changedFields()}")
  public ChannelResponse update(String orgId, String cid, ChannelPatchRequest request) {
    NotificationChannel channel = find(orgId, cid);
    if (request.name() != null && request.name().isBlank()) {
      throw new AppException(ErrorCode.VALIDATION_FAILED, BLANK_NAME);
    }
    String target =
        request.target() == null
            ? null
            : NotificationTargets.normalise(channel.getKind(), request.target());
    if (request.name() != null) {
      channel.rename(request.name());
    }
    if (request.enabled() != null) {
      channel.setEnabled(request.enabled());
    }
    if (target != null) {
      channel.replaceTarget(encrypt(target, cid));
    }
    return respond(channels.save(channel));
  }

  /**
   * Deletes a channel. Its rules cascade with it. Takes the org lock that a rules replace takes, so
   * a channel a replace is naming cannot be deleted under it.
   */
  @Transactional
  @Audited(
      action = "notification.channel_update",
      targetType = "notification_channel",
      target = "#cid",
      org = "#orgId",
      metadata = "{op: 'delete'}")
  public void delete(String orgId, String cid) {
    organizations.findByIdForUpdate(orgId);
    channels.delete(find(orgId, cid));
  }

  /**
   * Queues a test notification for the channel. Works when the channel is disabled, since the test
   * is how a user checks a channel before enabling it.
   *
   * @throws AppException NOT_FOUND for a channel of another org
   */
  @Transactional
  public void sendTest(String orgId, String cid, String userId) {
    find(orgId, cid);
    events.publish(new TestNotification(Ids.newUlid(), orgId, Instant.now(), cid, userId));
  }

  private NotificationChannel find(String orgId, String cid) {
    return channels
        .findByIdAndOrgId(cid, orgId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, NOT_FOUND_DETAIL));
  }

  private String encrypt(String target, String channelId) {
    return cipher.encrypt(target, context(channelId));
  }

  private ChannelResponse respond(NotificationChannel channel) {
    String target = cipher.decrypt(channel.getTargetEnc(), context(channel.getId()));
    return new ChannelResponse(
        channel.getId(),
        channel.getKind(),
        channel.getName(),
        channel.isEnabled(),
        NotificationTargets.mask(channel.getKind(), target),
        channel.getLastError(),
        channel.getLastErrorAt(),
        channel.getCreatedAt());
  }

  private static SecretContext context(String channelId) {
    return new SecretContext(TABLE, COLUMN, channelId);
  }
}
