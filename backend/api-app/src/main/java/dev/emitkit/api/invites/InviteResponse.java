package dev.emitkit.api.invites;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.OrgInvite;
import dev.emitkit.domain.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * A pending invite. It never carries the token or its hash. {@code expired} is true from {@code
 * expiresAt} onwards.
 */
public record InviteResponse(
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(requiredMode = REQUIRED) String email,
    @Schema(requiredMode = REQUIRED) Role role,
    @Schema(requiredMode = REQUIRED) String invitedByLogin,
    @Schema(requiredMode = REQUIRED) Instant createdAt,
    @Schema(requiredMode = REQUIRED) Instant expiresAt,
    @Schema(requiredMode = REQUIRED) boolean expired) {

  static InviteResponse of(OrgInvite invite, String invitedByLogin, Instant now) {
    return new InviteResponse(
        invite.getId(),
        invite.getEmail(),
        invite.getRole(),
        invitedByLogin,
        invite.getCreatedAt(),
        invite.getExpiresAt(),
        invite.isExpired(now));
  }
}
