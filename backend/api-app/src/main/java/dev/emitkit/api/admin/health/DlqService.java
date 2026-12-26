package dev.emitkit.api.admin.health;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.messaging.Queues;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpIOException;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.RabbitUtils;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the dead-letter queues over AMQP. Every read runs on a private channel that is closed
 * physically, so the messages it held unacked go back to their queue.
 */
@Service
public class DlqService {

  private static final Logger LOG = LoggerFactory.getLogger(DlqService.class);

  /** The most messages one peek takes from a queue. */
  static final int PEEK_LIMIT = 50;

  /** Hex characters kept from the payload digest: 128 bits, enough to tell messages apart. */
  private static final int DIGEST_HEX_LENGTH = 32;

  private static final String X_DEATH = "x-death";

  /** Where a message from a queue is published back to when it is requeued. */
  record Route(String exchange, String routingKey) {}

  /** The dead-letter queues the API serves, each with the route its messages return to. */
  static final Map<String, Route> ROUTES =
      Map.of(
          Queues.DLQ, new Route(Queues.JOBS_EXCHANGE, Queues.JOBS_ROUTING_KEY),
          Queues.PUBLISH_DLQ, new Route(Queues.PUBLISH_EXCHANGE, Queues.PUBLISH_ROUTING_KEY));

  private final ConnectionFactory connections;
  private final JsonMapper json;
  private final ReentrantLock lock = new ReentrantLock();

  public DlqService(ConnectionFactory connections, JsonMapper json) {
    this.connections = connections;
    this.json = json;
  }

  /**
   * The first {@link #PEEK_LIMIT} messages of {@code queue}, in queue order. Nothing is acked, so
   * every message stays in the queue.
   *
   * @throws AppException with NOT_FOUND when the queue is not one the API serves
   */
  public DlqListResponse list(String queue) {
    requireKnownQueue(queue);
    List<PeekedMessage> peeked = withPrivateChannel(channel -> peek(channel, queue));
    return new DlqListResponse(
        queue, peeked.size() == PEEK_LIMIT, peeked.stream().map(this::view).toList());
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
   * A physical close returns the messages the work left unacked to their queue. A failed close is
   * logged and not thrown, so it never fails work that succeeded.
   */
  <T> T withPrivateChannel(ChannelWork<T> work) {
    lock.lock();
    try (Connection connection = connections.createConnection()) {
      Channel channel = connection.createChannel(false);
      try {
        return work.apply(channel);
      } catch (IOException e) {
        throw new AmqpIOException(e);
      } finally {
        closeChannel(channel);
      }
    } finally {
      lock.unlock();
    }
  }

  /** Work on a private channel that may fail with a broker I/O error. */
  @FunctionalInterface
  interface ChannelWork<T> {
    T apply(Channel channel) throws IOException;
  }

  private static void requireKnownQueue(String queue) {
    if (!ROUTES.containsKey(queue)) {
      throw new AppException(ErrorCode.NOT_FOUND, "Unknown dead-letter queue.");
    }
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
    List<Map<?, ?>> deaths = deaths(message.headers());
    return new DlqMessageView(
        messageId(message.amqpMessageId(), message.body()),
        runId(message.body()),
        deaths.isEmpty() ? null : text(deaths.get(0).get("reason")),
        deathCount(deaths),
        message.exchange(),
        message.routingKey(),
        visibleHeaders(message.headers()));
  }

  /** The {@code runId} of a JSON object payload, or null for any other payload. */
  private @Nullable String runId(byte[] body) {
    try {
      JsonNode node = json.readTree(body);
      if (node == null || !node.isObject()) {
        return null;
      }
      JsonNode runId = node.get("runId");
      return runId != null && runId.isString() ? runId.asString() : null;
    } catch (JacksonException e) {
      return null;
    }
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

  private static long deathCount(List<Map<?, ?>> deaths) {
    long total = 0;
    for (Map<?, ?> death : deaths) {
      if (death.get("count") instanceof Number count) {
        total += count.longValue();
      }
    }
    return total;
  }

  /** Every header except {@code x-death}, as text. A null value stays null. */
  private static Map<String, @Nullable String> visibleHeaders(Map<String, Object> headers) {
    Map<String, @Nullable String> visible = new LinkedHashMap<>();
    headers.forEach((name, value) -> {
      if (!X_DEATH.equals(name)) {
        visible.put(name, text(value));
      }
    });
    return visible;
  }

  /** The text of an AMQP value: long strings and numbers as written, bytes as UTF-8. */
  private static @Nullable String text(@Nullable Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof byte[] bytes) {
      return new String(bytes, StandardCharsets.UTF_8);
    }
    return value.toString();
  }

  /**
   * Closes the channel for real rather than handing it back to the connection cache, which would
   * keep the unacked messages out of the queue. A failure is logged: the broker requeues the
   * messages once it notices the channel is gone.
   */
  private static void closeChannel(Channel channel) {
    RabbitUtils.setPhysicalCloseRequired(channel, true);
    try {
      channel.close();
    } catch (IOException | TimeoutException | RuntimeException e) {
      LOG.warn("Could not close a DLQ channel; the broker requeues its unacked messages", e);
    }
  }

  private static byte[] sha256(byte[] payload) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(payload);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every JVM provides SHA-256", e);
    }
  }

  /** One message as the broker handed it over, still unacked. */
  private record PeekedMessage(
      byte[] body,
      @Nullable String amqpMessageId,
      Map<String, Object> headers,
      String exchange,
      String routingKey) {}
}
