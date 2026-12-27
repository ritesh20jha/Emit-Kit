package dev.emitkit.api.access;

import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.auth.TokenAuthentication;
import dev.emitkit.api.auth.TokenAuthentication.TokenPrincipal;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberId;
import dev.emitkit.domain.OrgMemberRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/**
 * Checks that the signed-in user may perform a permission in an organization (spec v1 section 3). A
 * request that authenticated with an API token is checked against its org and its scopes instead
 * (spec v2 section 4.1).
 */
@Service
public class OrgAccessService {

  private final OrgMemberRepository orgMembers;

  public OrgAccessService(OrgMemberRepository orgMembers) {
    this.orgMembers = orgMembers;
  }

  /**
   * Returns the caller's membership in {@code orgId} when they may perform {@code p}. For a session
   * the caller is the signed-in user and their role must grant {@code p}. For a token the org must
   * be the token's org and its scopes must grant {@code p}; the membership then has no user and no
   * role.
   *
   * @throws AppException NOT_FOUND when the user is not a member, or the token belongs to another
   *     org; this also covers an org that does not exist, so its existence is not revealed.
   *     FORBIDDEN when the member's role, or the token's scopes, lack {@code p}
   */
  public Membership require(String orgId, Permission p) {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication instanceof TokenAuthentication token) {
      return requireForToken(token.getPrincipal(), orgId, p);
    }
    String userId = currentUserId();
    OrgMember member =
        orgMembers
            .findById(new OrgMemberId(orgId, userId))
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "organization not found"));
    if (!RolePermissions.of(member.getRole()).contains(p)) {
      throw new AppException(ErrorCode.FORBIDDEN, "your role does not allow " + p);
    }
    return new Membership(orgId, userId, member.getRole());
  }

  private static Membership requireForToken(TokenPrincipal token, String orgId, Permission p) {
    if (!token.orgId().equals(orgId)) {
      throw new AppException(ErrorCode.NOT_FOUND, "organization not found");
    }
    if (!TokenPermissions.of(token.scopes()).contains(p)) {
      throw new AppException(ErrorCode.FORBIDDEN, "token scope does not allow " + p);
    }
    return new Membership(orgId, null, null);
  }

  /**
   * The id of the signed-in user. The security chain answers 401 before a service runs, so a
   * missing principal is a wiring bug and fails with IllegalStateException. A token request has no
   * user; use {@link #currentUserIdOrNull()} where a token may reach the code.
   */
  public static String currentUserId() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null && authentication.getPrincipal() instanceof EmitKitUser user) {
      return user.userId();
    }
    throw new IllegalStateException("no EmitKitUser principal on the security context");
  }

  /**
   * The id of the signed-in user, or null when the request authenticated with an API token, which
   * has no user. A missing principal still fails with IllegalStateException, as in {@link
   * #currentUserId()}.
   */
  public static @Nullable String currentUserIdOrNull() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication instanceof TokenAuthentication) {
      return null;
    }
    return currentUserId();
  }
}
