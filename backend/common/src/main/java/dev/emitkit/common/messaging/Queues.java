package dev.emitkit.common.messaging;

import java.util.List;

/** Names of the RabbitMQ exchanges, queues and routing keys used by the job pipeline. */
public final class Queues {

  /** Direct exchange that carries generation jobs. */
  public static final String JOBS_EXCHANGE = "emitkit.jobs";

  /** Queue consumed by workers. */
  public static final String JOBS_QUEUE = "generation.jobs";

  /** Routing key that binds {@link #JOBS_QUEUE} to {@link #JOBS_EXCHANGE}. */
  public static final String JOBS_ROUTING_KEY = "generation";

  /** Retry queues in attempt order: index 0 holds attempt 1, and so on. */
  public static final List<String> RETRY_QUEUES =
      List.of("generation.retry.10s", "generation.retry.60s", "generation.retry.300s");

  /** Dead-letter queue for jobs that exhaust their attempts. */
  public static final String DLQ = "generation.dlq";

  /** Topic exchange that carries domain events. Routing key = event type. */
  public static final String EVENTS_EXCHANGE = "emitkit.events";

  /** Fanout exchange that delivers control commands to every worker. */
  public static final String CONTROL_EXCHANGE = "emitkit.control";

  /** Direct exchange that carries publish jobs. */
  public static final String PUBLISH_EXCHANGE = "emitkit.publish";

  /** Queue consumed by the publish workers. */
  public static final String PUBLISH_QUEUE = "publish.jobs";

  /** Routing key that binds {@link #PUBLISH_QUEUE} to {@link #PUBLISH_EXCHANGE}. */
  public static final String PUBLISH_ROUTING_KEY = "publish";

  /** Delay queue that parks a publish job between attempts. */
  public static final String PUBLISH_RETRY_QUEUE = "publish.retry";

  /** Dead-letter queue for publish jobs that exhaust their attempts. */
  public static final String PUBLISH_DLQ = "publish.dlq";

  /** Queue that receives every domain event. Bound to {@link #EVENTS_EXCHANGE} with key "#". */
  public static final String NOTIFICATIONS_DISPATCH_QUEUE = "notifications.dispatch";

  /** Queue of {@link NotificationDeliveryJob}s: one per (event, channel), or one direct job. */
  public static final String NOTIFICATIONS_DELIVER_QUEUE = "notifications.deliver";

  /**
   * Delay queues that park a failed notification delivery, in attempt order: 2 s, 10 s, then 60 s.
   * Each dead-letters back to {@link #NOTIFICATIONS_DELIVER_QUEUE} once its TTL expires.
   */
  public static final List<String> NOTIFICATIONS_RETRY_QUEUES =
      List.of("notifications.retry.2s", "notifications.retry.10s", "notifications.retry.60s");

  /** Number of attempts a job gets before it is dead-lettered. */
  public static final int MAX_ATTEMPTS = 3;

  private Queues() {}

  /**
   * Returns the retry queue to park a job in after a failed attempt: attempt 1 maps to the 10 s
   * queue, attempt 2 to 60 s, and attempt 3 to 300 s.
   *
   * @param attempt the attempt number of the retry being scheduled (failed attempt + 1), from 1 to
   *     {@link #MAX_ATTEMPTS}
   * @return the retry queue name
   * @throws IllegalArgumentException if {@code attempt} is outside 1 to {@link #MAX_ATTEMPTS}
   */
  public static String retryQueueFor(int attempt) {
    if (attempt < 1 || attempt > MAX_ATTEMPTS) {
      throw new IllegalArgumentException(
          "attempt must be between 1 and " + MAX_ATTEMPTS + ", was " + attempt);
    }
    return RETRY_QUEUES.get(attempt - 1);
  }
}
