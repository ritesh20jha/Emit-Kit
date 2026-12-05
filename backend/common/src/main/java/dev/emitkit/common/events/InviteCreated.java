package dev.emitkit.common.events;

import java.time.Instant;

/**
 * An organization invite was created. The event carries no token: the consumer loads the invite by
 * {@code inviteId} and decrypts the stored token itself.
 *
 * @param id the event id
 * @param orgId the organization the invite is for
 * @param occurredAt when the invite was created
 * @param inviteId the invite row id
 * @param email the invited email address
 * @param role {@code ADMIN}, {@code EDITOR} or {@code VIEWER}
 * @param invitedByUserId the user who created the invite
 * @param expiresAt when the invite expires
 */
public record InviteCreated(
    String id,
    String orgId,
    Instant occurredAt,
    String inviteId,
    String email,
    String role,
    String invitedByUserId,
    Instant expiresAt)
    implements DomainEvent {}
