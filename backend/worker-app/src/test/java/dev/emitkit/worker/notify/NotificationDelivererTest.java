package dev.emitkit.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.messaging.NotificationDeliveryJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.NotificationChannel;
import dev.emitkit.domain.NotificationChannelKind;
import dev.emitkit.domain.NotificationChannelRepository;
import dev.emitkit.domain.NotificationMuteRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The deliverer's failure paths with mocks, so each one is checked in isolation. The rules pinned
 * here: a claim that cannot be taken drops the job without a send (R4); a send that returned
 * normally is never retried, whatever happens to the error bookkeeping after it (R5).
 */
class NotificationDelivererTest {

  private static final String CHANNEL = "channel-1";
  private static final String ORG = "org-1";

  private final NotificationSender slack = mock(NotificationSender.class);
  private final FeatureFlags flags = mock(FeatureFlags.class);
  private final NotificationChannelRepository channels = mock(NotificationChannelRepository.class);
  private final SecretCipher cipher = mock(SecretCipher.class);
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> ops = mock(ValueOperations.class);

  private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
  private NotificationDeliverer deliverer;
  private RunFinished event;
  private String json;

  @BeforeEach
  void setUp() {
    when(slack.kind()).thenReturn(NotificationChannelKind.SLACK);
    when(redis.opsForValue()).thenReturn(ops);
    when(flags.isEnabled(any(), eq(ORG))).thenReturn(true);
    TransactionTemplate tx = new TransactionTemplate(mock(PlatformTransactionManager.class));
    deliverer =
        new NotificationDeliverer(
            List.of(),
            List.of(slack),
            flags,
            channels,
            mock(NotificationMuteRepository.class),
            cipher,
            redis,
            rabbit,
            tx,
            "http://localhost:5173");
    event =
        new RunFinished(
            "event-1",
            ORG,
            Instant.parse("2026-12-27T10:00:00Z"),
            "run-1",
            "proj-1",
            "acme/petstore",
            null,
            "FAILED",
            "MANUAL",
            null,
            null,
            null);
    json = DomainEventCodec.toJson(event);
    when(channels.findById(CHANNEL)).thenReturn(Optional.of(channel()));
    when(cipher.decrypt(anyString(), any())).thenReturn("https://hooks.example.test/T");
  }

  @Test
  void claimStoreDown_dropsTheJob_withoutSending_andRecordsTheLoss() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
        .thenThrow(new RedisConnectionFailureException("redis down"));
    var stored = channel();
    when(channels.findByIdForUpdate(CHANNEL)).thenReturn(Optional.of(stored));

    deliverer.onJob(new NotificationDeliveryJob(json, CHANNEL, 0));

    verify(slack, never()).send(any(), any(), any());
    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(Object.class));
    // R19: the loss is visible on the channel, and it is not retried.
    assertThat(stored.getLastError())
        .isEqualTo("claim unavailable: RedisConnectionFailureException");
  }

  @Test
  void claimStoreDown_directJob_loggedOnly_noChannelWrite() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
        .thenThrow(new RedisConnectionFailureException("redis down"));

    deliverer.onJob(new NotificationDeliveryJob(json, null, 0));

    verify(channels, never()).findByIdForUpdate(anyString());
    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(Object.class));
  }

  @Test
  void sendReturned_clearingTheErrorFails_stillNoRetry() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
    var stored = channel();
    stored.recordError("PermanentSendException: earlier", Instant.now());
    when(channels.findById(CHANNEL)).thenReturn(Optional.of(stored));
    when(channels.findByIdForUpdate(CHANNEL))
        .thenThrow(new DataAccessResourceFailureException("database down"));

    deliverer.onJob(new NotificationDeliveryJob(json, CHANNEL, 0));

    verify(slack).send(any(), any(), any());
    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(Object.class));
  }

  @Test
  void transientFailure_retryPublishFails_loggedAndAcked() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
    org.mockito.Mockito.doThrow(new TransientSendException("fake transient"))
        .when(slack)
        .send(any(), any(), any());
    org.mockito.Mockito.doThrow(new AmqpException("broker unavailable"))
        .when(rabbit)
        .convertAndSend(eq(""), eq(Queues.NOTIFICATIONS_RETRY_QUEUES.get(0)), any(Object.class));

    var stored = channel();
    when(channels.findByIdForUpdate(CHANNEL)).thenReturn(Optional.of(stored));

    // Returns normally: the listener acks, so the failed publish does not requeue anything.
    deliverer.onJob(new NotificationDeliveryJob(json, CHANNEL, 0));

    verify(slack).send(any(), any(), any());
    // R19: the lost retry is recorded on the channel, once, and nothing else is published.
    assertThat(stored.getLastError()).isEqualTo("retry not scheduled: AmqpException");
    verify(rabbit, org.mockito.Mockito.times(1))
        .convertAndSend(anyString(), anyString(), any(Object.class));
  }

  @Test
  void recordingTheErrorFails_stillAcked() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
    org.mockito.Mockito.doThrow(new PermanentSendException("fake permanent"))
        .when(slack)
        .send(any(), any(), any());
    when(channels.findByIdForUpdate(CHANNEL))
        .thenThrow(new DataAccessResourceFailureException("database down"));

    deliverer.onJob(new NotificationDeliveryJob(json, CHANNEL, 0));

    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(Object.class));
  }

  private static NotificationChannel channel() {
    return new NotificationChannel(
        CHANNEL, ORG, NotificationChannelKind.SLACK, "Team", "ciphertext", true, "user-1");
  }

  @Test
  void firstAttempt_claimedUnderTheBriefKey() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

    deliverer.onJob(new NotificationDeliveryJob(json, CHANNEL, 0));

    verify(ops)
        .setIfAbsent(eq("emitkit:notif:claim:event-1:" + CHANNEL), eq("1"), any(Duration.class));
    verify(slack).send(any(), any(), any());
  }

  @Test
  void retryAttempt_claimedUnderItsOwnKey_neverSkipped() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

    deliverer.onJob(new NotificationDeliveryJob(json, CHANNEL, 1));

    verify(ops)
        .setIfAbsent(
            eq("emitkit:notif:claim:event-1:" + CHANNEL + ":1"), eq("1"), any(Duration.class));
    verify(slack).send(any(), any(), any());
  }

  @Test
  void retryAttempt_claimHeld_noSend() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

    deliverer.onJob(new NotificationDeliveryJob(json, CHANNEL, 2));

    verify(slack, never()).send(any(), any(), any());
    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(Object.class));
  }
}
