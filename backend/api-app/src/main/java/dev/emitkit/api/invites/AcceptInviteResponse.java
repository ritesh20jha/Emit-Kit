package dev.emitkit.api.invites;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.Role;
import io.swagger.v3.oas.annotations.media.Schema;

/** The organization the caller joined, and the role they were given. */
public record AcceptInviteResponse(
    @Schema(requiredMode = REQUIRED) String orgId, @Schema(requiredMode = REQUIRED) Role role) {}
