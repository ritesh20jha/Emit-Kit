package dev.emitkit.api.auth;

import dev.emitkit.api.tokens.TokenScope;
import java.util.List;
import java.util.Set;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * The security context of a request that authenticated with an API token. It replaces the session
 * context for that request. The credential is never kept: {@link #getCredentials()} is empty.
 */
public class TokenAuthentication extends AbstractAuthenticationToken {

  private final TokenPrincipal principal;

  public TokenAuthentication(TokenPrincipal principal) {
    super(List.of(new SimpleGrantedAuthority("ROLE_TOKEN")));
    this.principal = principal;
    setAuthenticated(true);
  }

  @Override
  public Object getCredentials() {
    return "";
  }

  @Override
  public TokenPrincipal getPrincipal() {
    return principal;
  }

  /** The token id, never the plaintext, prefix or hash. */
  @Override
  public String getName() {
    return principal.tokenId();
  }

  /**
   * The API token a request authenticated with.
   *
   * @param tokenId the id of the {@code api_tokens} row
   * @param orgId the org the token belongs to
   * @param scopes the scopes the token carries; the record keeps an unmodifiable copy
   */
  public record TokenPrincipal(String tokenId, String orgId, Set<TokenScope> scopes) {

    public TokenPrincipal {
      scopes = Set.copyOf(scopes);
    }
  }
}
