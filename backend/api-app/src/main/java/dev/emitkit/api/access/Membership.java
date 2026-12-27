package dev.emitkit.api.access;

import dev.emitkit.domain.Role;
import org.jspecify.annotations.Nullable;

/**
 * The caller's membership in an organization, as checked by {@link OrgAccessService}. For a token
 * request {@code userId} and {@code role} are null: a token has no user and no org role.
 */
public record Membership(String orgId, @Nullable String userId, @Nullable Role role) {}
