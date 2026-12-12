package dev.emitkit.api.tokens;

import dev.emitkit.api.access.Membership;
import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.audit.Audited;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.ApiToken;
import dev.emitkit.domain.ApiTokenRepository;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates, lists and revokes API tokens. The endpoints are behind {@code API_TOKENS}. The flag is
 * checked by the interceptor, from the org in the path or from the token's org.
 */
@Service
public class TokenService {

  /** The 404 detail for a missing token, or one the caller may not see. */
  static final String TOKEN_NOT_FOUND = "token not found";

  private final ApiTokenRepository tokens;
  private final OrgAccessService orgAccess;
  private final Clock clock;

  public TokenService(ApiTokenRepository tokens, OrgAccessService orgAccess, Clock clock) {
    this.tokens = tokens;
    this.orgAccess = orgAccess;
    this.clock = clock;
  }

  /** The active tokens of an org, newest first. Never carries the hash or the plaintext. */
  public List<TokenResponse> list(String orgId) {
    return tokens.findByOrgIdAndRevokedAtIsNullOrderByCreatedAtDesc(orgId).stream()
        .map(TokenService::toResponse)
        .toList();
  }

  /**
   * Creates a token and returns it with its plaintext, the only time the plaintext is returned.
   * Scopes are checked against the enum and de-duplicated in request order.
   *
   * @throws AppException VALIDATION_FAILED ("unknown scope: ...") for a scope that is not in the
   *     enum
   */
  @Transactional
  @Audited(
      action = "token.create",
      targetType = "api_token",
      target = "#result.id()",
      org = "#orgId",
      metadata = "{'name': #result.name(), 'scopes': #result.scopes()}")
  public CreateTokenResponse create(String orgId, String createdBy, CreateTokenRequest request) {
    List<String> scopes =
        request.scopes().stream()
            .map(scope -> TokenScope.fromWire(scope).wireName())
            .distinct()
            .toList();
    TokenGenerator.GeneratedToken generated = TokenGenerator.generate();
    // Postgres keeps microseconds, so the in-memory value is cut to match what GET returns.
    ApiToken token =
        tokens.save(
            new ApiToken(
                null,
                orgId,
                request.name(),
                generated.hash(),
                generated.prefix(),
                scopes,
                createdBy,
                clock.instant().truncatedTo(ChronoUnit.MICROS),
                request.expiresAt()));
    return new CreateTokenResponse(
        generated.plaintext(),
        token.getId(),
        token.getName(),
        token.getPrefix(),
        token.getScopes(),
        token.getCreatedAt(),
        token.getExpiresAt());
  }

  /**
   * The admin check for a route that names a token by id. The token's org comes from the token, and
   * a caller who is not a member of that org gets NOT_FOUND "token not found", the same answer as a
   * missing token, so a 404 never shows that a token exists. An editor of the org gets FORBIDDEN.
   *
   * @return the caller's membership in the token's org, when the caller may edit members
   * @throws AppException NOT_FOUND ("token not found") for a missing token or a non-member;
   *     FORBIDDEN when the caller's role lacks MEMBER_ROLE_EDIT
   */
  public Membership requireAdminOf(String tokenId) {
    String orgId =
        tokens.findById(tokenId).map(ApiToken::getOrgId).orElseThrow(TokenService::tokenNotFound);
    try {
      return orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    } catch (AppException e) {
      if (e.code() == ErrorCode.NOT_FOUND) {
        throw tokenNotFound();
      }
      throw e;
    }
  }

  /**
   * Revokes a token. Revoking a token that is already revoked is a no-op that still returns
   * normally and still records an audit row.
   *
   * @throws AppException NOT_FOUND ("token not found") for a missing token, or one that belongs to
   *     another org than {@code orgId}
   */
  @Transactional
  @Audited(action = "token.revoke", targetType = "api_token", target = "#tokenId", org = "#orgId")
  public void revoke(String orgId, String tokenId) {
    ApiToken token = tokens.findById(tokenId).orElseThrow(TokenService::tokenNotFound);
    if (!token.getOrgId().equals(orgId)) {
      throw tokenNotFound();
    }
    token.revoke(clock.instant());
  }

  private static AppException tokenNotFound() {
    return new AppException(ErrorCode.NOT_FOUND, TOKEN_NOT_FOUND);
  }

  private static TokenResponse toResponse(ApiToken token) {
    return new TokenResponse(
        token.getId(),
        token.getName(),
        token.getPrefix(),
        token.getScopes(),
        token.getCreatedBy(),
        token.getCreatedAt(),
        token.getLastUsedAt(),
        token.getExpiresAt());
  }
}
