package dev.emitkit.api.admin.health;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import dev.emitkit.api.audit.AuditRecorder;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.messaging.Queues;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpIOException;
import org.springframework.amqp.rabbit.connection.ChannelProxy;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.RabbitUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads and acts on the dead-letter queues over AMQP. Every read or action runs on a private
 * channel that is closed physically, so the messages it held unacked go back to their queue.
 */
@Service
public class DlqService {

  private static final Logger LOG = LoggerFactory.getLogger(DlqService.class);

  /** The most messages one peek takes from a queue. */
  static final int PEEK_LIMIT = 50;

  /** The most messages one action looks through to find its target. */
  static final int SCAN_LIMIT = 1000;

  /** Hex characters kept from the payload digest: 128 bits, enough to tell messages apart. */
  private static final int DIGEST_HEX_LENGTH = 32;

  /** How long a request waits for another DLQ request to finish. */
  private static final Duration LOCK_WAIT = Duration.ofSeconds(10);

  /** How long a read waits for a running DLQ request before it reads without the lock. */
  private static final Duration IDLE_WAIT = Duration.ofMillis(500);

  /**
   * How long a requeue waits for the broker to confirm its publish; a timeout fails the requeue.
   */
  private static final long CONFIRM_TIMEOUT_MILLIS = 5_000;

  /**
   * How long a physical close may take before the request moves on and the close finishes alone.
   */
  private static final Duration CLOSE_WAIT = Duration.ofSeconds(5);

  private static final String X_DEATH = "x-death";

  /** Where a message from a queue is published back to when it is requeued. */
  record Route(String exchange, String routingKey) {}

  /** The dead-letter queues the API serves, each with the route its messages return to. */
  static final Map<String, Route> ROUTES =
      Map.of(
          Queues.DLQ, new Route(Queues.JOBS_EXCHANGE, Queues.JOBS_ROUTING_KEY),
          Queues.PUBLISH_DLQ, new Route(Queues.PUBLISH_EXCHANGE, Queues.PUBLISH_ROUTING_KEY));

  /** An action on one message: its audit name and the outcome it reports. */
  private enum Action {
    REQUEUE("dlq.requeue", DlqActionOutcome.REQUEUED),
    DISCARD("dlq.discard", DlqActionOutcome.DISCARDED);

    private final String auditAction;
    private final DlqActionOutcome outcome;

    Action(String auditAction, DlqActionOutcome outcome) {
      this.auditAction = auditAction;
      this.outcome = outcome;
    }
  }

  private final ConnectionFactory connections;
  private final JsonMapper json;
  private final AuditRecorder audit;
  private final EntityManager entities;
  private final ReentrantLock lock = new ReentrantLock();

  public DlqService(
      ConnectionFactory connections, JsonMapper json, AuditRecorder audit, EntityManager entities) {
    this.connections = connections;
    this.json = json;
    this.audit = audit;
    this.entities = entities;
  }

  /**
   * The first {@link #PEEK_LIMIT} messages of {@code queue}, in queue order. Nothing is acked, so
   * every message stays in the queue.
   *
   * @throws AppException with NOT_FOUND when the queue is not one the API serves
   */
  public DlqListResponse list(String queue) {
    routeOf(queue); // rejects a queue the API does not serve
    List<PeekedMessage> peeked = withPrivateChannel(queue, null, channel -> peek(channel, queue));
    return new DlqListResponse(
        queue, peeked.size() == PEEK_LIMIT, peeked.stream().map(this::view).toList());
  }

  /**
   * Sends one message back to the queue its work came from, and records the action.
   *
   * <p>The audit row is written and flushed before the message is acked, so a failed audit or
   * insert leaves the message in the dead-letter queue. The publish is confirmed before the ack, so
   * a crash in between delivers the job twice rather than losing it.
   *
   * @throws AppException with NOT_FOUND for an unknown queue or a message outside the first {@link
   *     #SCAN_LIMIT}, and with CONFLICT when another DLQ request holds the lock too long
   */
  @Transactional
  public DlqActionResponse requeue(String queue, String messageId) {
    return act(queue, messageId, Action.REQUEUE);
  }

  /**
   * Removes one message from its dead-letter queue, and records the action.
   *
   * @throws AppException with NOT_FOUND for an unknown queue or a message outside the first {@link
   *     #SCAN_LIMIT}, and with CONFLICT when another DLQ request holds the lock too long
   */
  @Transactional
  public DlqActionResponse discard(String queue, String messageId) {
    return act(queue, messageId, Action.DISCARD);
  }

  /**
   * Reads {@code read} while no DLQ request holds messages unacked, so the read counts every
   * message. Waits at most {@link #IDLE_WAIT} for the lock; when it is not free by then, reads
   * without it, so a read is never delayed for longer than that.
   */
  <T> T readWhileIdle(Supplier<T> read) {
    boolean locked = false;
    try {
      locked = lock.tryLock(IDLE_WAIT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    try {
      return read.get();
    } finally {
      if (locked) {
        lock.unlock();
      }
    }
  }

  /**
   * The id an operator sees for a message: its AMQP {@code message_id} when set, otherwise the
   * start of the SHA-256 of the payload. The same message gets the same id on every peek.
   */
  static String messageId(@Nullable String amqpMessageId, byte[] payload) {
    if (amqpMessageId != null && !amqpMessageId.isBlank()) {
      return amqpMessageId;
    }
    return HexFormat.of().formatHex(sha256(payload)).substring(0, DIGEST_HEX_LENGTH);
  }

  /**
   * Runs {@code work} on a new channel while holding the lock, then closes the channel physically.
   * A physical close returns the messages the work left unacked to their queue. A failed or slow
   * close is logged and not thrown, so it never fails work that succeeded.
   */
  <T> T withPrivateChannel(String queue, @Nullable String messageId, ChannelWork<T> work) {
    acquireLock();
    try (Connection connection = connections.createConnection()) {
      Channel proxy = connection.createChannel(false);
      try {
        return work.apply(targetOf(proxy));
      } catch (IOException e) {
        throw new AmqpIOException(e);
      } finally {
        closeChannel(proxy, queue, messageId);
      }
    } finally {
      lock.unlock();
    }
  }

  /**
   * The channel under the caching proxy. The work runs on it, not on the proxy: the proxy swaps a
   * closed channel for a new one on any call but ack and nack, so publishes and confirms would
   * silently go out on a different channel. A closed target throws instead.
   */
  private static Channel targetOf(Channel channel) {
    return channel instanceof ChannelProxy proxy ? proxy.getTargetChannel() : channel;
  }

  /** Work on a private channel that may fail with a broker I/O error. */
  @FunctionalInterface
  interface ChannelWork<T> {
    T apply(Channel channel) throws IOException;
  }

  private DlqActionResponse act(String queue, String messageId, Action action) {
    Route route = routeOf(queue);
    return withPrivateChannel(
        queue,
        messageId,
        channel -> {
          Delivery target = find(channel, queue, messageId);
          if (target == null) {
            throw new AppException(ErrorCode.NOT_FOUND, "message not in the first " + SCAN_LIMIT);
          }
          PayloadIds ids = payloadIds(target.body());
          Map<String, @Nullable Object> metadata = new HashMap<>();
          metadata.put("queue", queue);
          metadata.put("runId", ids.runId());
          metadata.put("jobId", ids.jobId());
          audit.record(null, action.auditAction, "DLQ_MESSAGE", messageId, metadata);
          entities.flush();
          if (action == Action.REQUEUE) {
            publish(channel, route, target);
          }
          channel.basicAck(target.deliveryTag(), false);
          logIfNotCommitted(queue, action, messageId, ids);
          return new DlqActionResponse(queue, messageId, action.outcome);
        });
  }

  /**
   * Looks through {@code queue}, in order, for the message with {@code messageId}. Every message
   * passed over stays unacked, so the channel's physical close returns it to the queue. Returns
   * null when none of the first {@link #SCAN_LIMIT} messages matches.
   */
  private static @Nullable Delivery find(Channel channel, String queue, String messageId)
      throws IOException {
    for (int scanned = 0; scanned < SCAN_LIMIT; scanned++) {
      GetResponse response = channel.basicGet(queue, false);
      if (response == null) {
        return null;
      }
      String id = messageId(response.getProps().getMessageId(), response.getBody());
      if (id.equals(messageId)) {
        return new Delivery(
            response.getEnvelope().getDeliveryTag(), response.getBody(), response.getProps());
      }
    }
    return null;
  }

  /**
   * Publishes the message to its queue's route and waits for the confirm. The publish is mandatory,
   * so a message no queue takes comes back before its confirm and fails the action.
   */
  private static void publish(Channel channel, Route route, Delivery target) throws IOException {
    AtomicBoolean unroutable = new AtomicBoolean();
    channel.addReturnListener(
        (replyCode, replyText, exchange, routingKey, props, body) -> unroutable.set(true));
    channel.confirmSelect();
    channel.basicPublish(
        route.exchange(),
        route.routingKey(),
        true,
        withoutDeathHeader(target.properties()),
        target.body());
    try {
      if (!channel.waitForConfirms(CONFIRM_TIMEOUT_MILLIS)) {
        throw new IOException("the broker rejected the publish");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while waiting for the publish confirm", e);
    } catch (TimeoutException e) {
      throw new IOException("no publish confirm within " + CONFIRM_TIMEOUT_MILLIS + " ms", e);
    }
    if (unroutable.get()) {
      throw new IOException("no queue is bound to " + route.exchange() + " for the message");
    }
  }

  /** The properties of a delivery, with the {@code x-death} header removed. */
  private static AMQP.BasicProperties withoutDeathHeader(AMQP.BasicProperties properties) {
    AMQP.BasicProperties.Builder builder = properties.builder();
    if (properties.getHeaders() != null) {
      Map<String, Object> headers = new HashMap<>(properties.getHeaders());
      headers.remove(X_DEATH);
      builder.headers(headers);
    }
    return builder.build();
  }

  /**
   * Logs at ERROR when the transaction does not commit after the ack. The message is then gone from
   * the queue, and its audit row may not have been kept, so the operator has to look at it.
   */
  private static void logIfNotCommitted(
      String queue, Action action, String messageId, PayloadIds ids) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCompletion(int status) {
            if (status != STATUS_COMMITTED) {
              LOG.error(
                  "DLQ action {} on {} acked message {} (runId {}, jobId {}) but the transaction"
                      + " did not commit; its audit row may not have been kept",
                  action.auditAction,
                  queue,
                  messageId,
                  ids.runId(),
                  ids.jobId());
            }
          }
        });
  }

  /** The route of a served queue. @throws AppException NOT_FOUND for any other queue */
  private static Route routeOf(String queue) {
    Route route = ROUTES.get(queue);
    if (route == null) {
      throw new AppException(ErrorCode.NOT_FOUND, "Unknown dead-letter queue.");
    }
    return route;
  }

  /**
   * Takes the lock for one request. Another request that holds it for longer than the wait gets a
   * CONFLICT instead of a hang.
   */
  private void acquireLock() {
    try {
      if (lock.tryLock(LOCK_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        return;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    throw new AppException(
        ErrorCode.CONFLICT, "Another dead-letter queue request is still running. Try again.");
  }

  private static List<PeekedMessage> peek(Channel channel, String queue) throws IOException {
    List<PeekedMessage> messages = new ArrayList<>();
    while (messages.size() < PEEK_LIMIT) {
      GetResponse response = channel.basicGet(queue, false);
      if (response == null) {
        break;
      }
      AMQP.BasicProperties properties = response.getProps();
      messages.add(
          new PeekedMessage(
              response.getBody(),
              properties.getMessageId(),
              properties.getHeaders() == null ? Map.of() : properties.getHeaders(),
              response.getEnvelope().getExchange(),
              response.getEnvelope().getRoutingKey()));
    }
    return messages;
  }

  private DlqMessageView view(PeekedMessage message) {
    PayloadIds ids = payloadIds(message.body());
    List<Map<?, ?>> deaths = deaths(message.headers());
    return new DlqMessageView(
        messageId(message.amqpMessageId(), message.body()),
        ids.runId(),
        ids.jobId(),
        deathReason(deaths),
        deathCount(deaths),
        message.exchange(),
        message.routingKey(),
        visibleHeaders(message.headers()));
  }

  /** The ids a JSON object payload names. Any other payload names neither. */
  private PayloadIds payloadIds(byte[] body) {
    try {
      JsonNode node = json.readTree(body);
      if (node == null || !node.isObject()) {
        return PayloadIds.NONE;
      }
      return new PayloadIds(textField(node, "runId"), textField(node, "jobId"));
    } catch (JacksonException e) {
      return PayloadIds.NONE;
    }
  }

  /** The text of a string field, or null when the field is absent or not a string. */
  private static @Nullable String textField(JsonNode node, String name) {
    JsonNode field = node.get(name);
    return field != null && field.isString() ? field.asString() : null;
  }

  /** The entries RabbitMQ adds to {@code x-death}, one per queue the message died in. */
  private static List<Map<?, ?>> deaths(Map<String, Object> headers) {
    List<Map<?, ?>> deaths = new ArrayList<>();
    if (headers.get(X_DEATH) instanceof List<?> entries) {
      for (Object entry : entries) {
        if (entry instanceof Map<?, ?> death) {
          deaths.add(death);
        }
      }
    }
    return deaths;
  }

  /** The reason of the first death, or null when the message was never dead-lettered. */
  private static @Nullable String deathReason(List<Map<?, ?>> deaths) {
    if (deaths.isEmpty() || deaths.getFirst().get("reason") == null) {
      return null;
    }
    return text(deaths.getFirst().get("reason"));
  }

  private static long deathCount(List<Map<?, ?>> deaths) {
    long total = 0;
    for (Map<?, ?> death : deaths) {
      if (death.get("count") instanceof Number count) {
        total += count.longValue();
      }
    }
    return total;
  }

  /** Every header except {@code x-death}, as text. Headers with no value are left out. */
  private static Map<String, String> visibleHeaders(Map<String, Object> headers) {
    Map<String, String> visible = new LinkedHashMap<>();
    headers.forEach((name, value) -> {
      if (!X_DEATH.equals(name) && value != null) {
        visible.put(name, text(value));
      }
    });
    return visible;
  }

  /** The text of an AMQP value: long strings and numbers as written, bytes as UTF-8. */
  private static String text(Object value) {
    if (value instanceof byte[] bytes) {
      return new String(bytes, StandardCharsets.UTF_8);
    }
    return value.toString();
  }

  /**
   * Closes the channel for real rather than handing it back to the connection cache, which would
   * keep the unacked messages out of the queue. The close runs on its own thread, because the
   * broker may not answer it for a long time, and this waits at most {@link #CLOSE_WAIT}. A close
   * that is still running after that finishes by itself; the broker requeues the messages then.
   */
  private static void closeChannel(Channel channel, String queue, @Nullable String messageId) {
    String subject = subject(queue, messageId);
    Thread closer =
        Thread.ofVirtual().name("dlq-channel-close").start(() -> closePhysically(channel, subject));
    try {
      if (!closer.join(CLOSE_WAIT)) {
        LOG.warn("Closing the DLQ channel for {} took over {} s", subject, CLOSE_WAIT.toSeconds());
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      LOG.warn("Interrupted while closing the DLQ channel for {}", subject);
    }
  }

  /** Closes the channel physically on the calling thread, which is where the flag applies. */
  private static void closePhysically(Channel channel, String subject) {
    RabbitUtils.setPhysicalCloseRequired(channel, true);
    try {
      channel.close();
    } catch (IOException | TimeoutException | RuntimeException e) {
      LOG.warn("Could not close the DLQ channel for {}", subject, e);
    }
  }

  /** How a log line names what a request worked on. */
  private static String subject(String queue, @Nullable String messageId) {
    return messageId == null ? "queue " + queue : "message " + messageId + " on " + queue;
  }

  private static byte[] sha256(byte[] payload) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(payload);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every JVM provides SHA-256", e);
    }
  }

  /** The ids a payload names; both are null when the payload names neither. */
  private record PayloadIds(@Nullable String runId, @Nullable String jobId) {
    static final PayloadIds NONE = new PayloadIds(null, null);
  }

  /** One message as the broker handed it over, still unacked. */
  private record PeekedMessage(
      byte[] body,
      @Nullable String amqpMessageId,
      Map<String, Object> headers,
      String exchange,
      String routingKey) {}

  /** The message an action acts on, still unacked, with what the broker sent along. */
  private record Delivery(long deliveryTag, byte[] body, AMQP.BasicProperties properties) {}
}
