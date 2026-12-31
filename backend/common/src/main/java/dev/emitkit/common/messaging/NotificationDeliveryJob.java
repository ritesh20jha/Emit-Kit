package dev.emitkit.common.messaging;

import org.jspecify.annotations.Nullable;

/**
 * Work item published to {@link Queues#NOTIFICATIONS_DELIVER_QUEUE}. The event travels as the raw
 * envelope JSON, so the deliverer decodes it with the same codec as the dispatcher.
 *
 * @param eventJson the event envelope, exactly as received on {@link Queues#EVENTS_EXCHANGE}
 * @param channelId the notification channel to send to, or {@code null} for a direct job. A direct
 *     job goes to the {@code DirectNotificationHandler} that supports the event, with no channel,
 *     no rules and no {@code last_error} write.
 * @param failedAttempts the number of failed sends so far: 0 for the first send. A job with a count
 *     above 0 is a retry. It takes its own claim, keyed with the count, so a redelivered retry is
 *     never sent twice.
 */
public record NotificationDeliveryJob(
    String eventJson, @Nullable String channelId, int failedAttempts) {}
