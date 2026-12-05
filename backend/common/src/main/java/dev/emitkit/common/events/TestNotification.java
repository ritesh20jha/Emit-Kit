package dev.emitkit.common.events;

import java.time.Instant;

/**
 * A notification channel test was requested.
 *
 * @param id the event id
 * @param orgId the organization that owns the channel
 * @param occurredAt when the test was requested
 * @param channelId the notification channel to test
 * @param requestedByUserId the user who requested the test
 */
public record TestNotification(
    String id, String orgId, Instant occurredAt, String channelId, String requestedByUserId)
    implements DomainEvent {}
