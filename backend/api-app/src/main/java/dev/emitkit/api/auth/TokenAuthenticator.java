package dev.emitkit.api.auth;

import dev.emitkit.api.auth.TokenAuthentication.TokenPrincipal;
import dev.emitkit.api.tokens.TokenGenerator;
import dev.emitkit.api.tokens.TokenScope;
import dev.emitkit.common.error.AppException;
import dev.emitkit.domain.ApiToken;
import dev.emitkit.domain.ApiTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns a plaintext API token into its principal. A malformed, unknown, wrong, revoked or expired
 * token all give the same empty answer, so the caller cannot tell them apart.
 */
@Component
public class TokenAuthenticator {

  private static final Logger LOG = LoggerFactory.getLogger(TokenAuthenticator.class);

  /** last_used_at is rewritten only when the stored value is older than this. */
  private static final Duration USE_WRITE_WINDOW = Duration.ofMinutes(1);

  /** {@code ek_} and the 8-character prefix, then {@code _} and the 32-character secret. */
  private static final Pattern FORMAT = Pattern.compile("ek_([0-9A-Za-z]{8})_([0-9A-Za-z]{32})");

  private final ApiTokenRepository tokens;
  private final Clock clock;

  public TokenAuthenticator(ApiTokenRepository tokens, Clock clock) {
    this.tokens = tokens;
    this.clock = clock;
  }

  /**
   * Authenticates a plaintext token. The hash is compared in constant time. The plaintext, its
   * prefix and its hash are never logged.
   *
   * @param plaintext the full token, such as {@code ek_...}
   * @return the token's principal, or empty when the token does not authenticate
   */
  public Optional<TokenPrincipal> authenticate(String plaintext) {
    Matcher matcher = FORMAT.matcher(plaintext);
    if (!matcher.matches()) {
      return Optional.empty();
    }
    byte[] computed = TokenGenerator.hash(plaintext).getBytes(StandardCharsets.US_ASCII);
    for (ApiToken candidate : tokens.findByPrefix(matcher.group(1))) {
      byte[] stored = candidate.getTokenHash().getBytes(StandardCharsets.US_ASCII);
      if (MessageDigest.isEqual(computed, stored)) {
        return active(candidate, clock.instant());
      }
    }
    return Optional.empty();
  }

  /**
   * Records a use of the token for {@code last_used_at}. The row is written at most once a minute,
   * so a busy token does not write on every request.
   *
   * @param tokenId the id of the token that just authenticated
   */
  public void recordUse(String tokenId) {
    Instant now = clock.instant();
    tokens.touchLastUsed(tokenId, now, now.minus(USE_WRITE_WINDOW));
  }

  private static Optional<TokenPrincipal> active(ApiToken token, Instant now) {
    boolean expired = token.getExpiresAt() != null && !token.getExpiresAt().isAfter(now);
    if (token.getRevokedAt() != null || expired) {
      LOG.debug("API token {} is revoked or expired", token.getId());
      return Optional.empty();
    }
    return Optional.of(new TokenPrincipal(token.getId(), token.getOrgId(), scopesOf(token)));
  }

  /**
   * The scopes this release knows. A stored value it does not know is skipped, so a scope removed
   * in a later release cannot turn into a 500.
   */
  private static Set<TokenScope> scopesOf(ApiToken token) {
    Set<TokenScope> scopes = EnumSet.noneOf(TokenScope.class);
    for (String wire : token.getScopes()) {
      try {
        scopes.add(TokenScope.fromWire(wire));
      } catch (AppException e) {
        LOG.warn("API token {} has a scope this release does not know; skipped", token.getId());
      }
    }
    return scopes;
  }
}
