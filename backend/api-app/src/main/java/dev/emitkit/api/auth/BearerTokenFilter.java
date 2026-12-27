package dev.emitkit.api.auth;

import static dev.emitkit.api.auth.SecurityProblems.FORBIDDEN_BODY;
import static dev.emitkit.api.auth.SecurityProblems.NOT_FOUND_BODY;
import static dev.emitkit.api.auth.SecurityProblems.UNAUTHENTICATED_BODY;

import dev.emitkit.api.audit.AuditActorContext;
import dev.emitkit.api.auth.TokenAuthentication.TokenPrincipal;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.AuditActorType;
import dev.emitkit.domain.FeatureFlags;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates a request that carries an API token, {@code Authorization: Bearer ek_...}, as a
 * service principal for the rest of the chain. Any other request passes through untouched.
 *
 * <p>The token context replaces any session context for the request and is never saved, so a token
 * request creates no session. Not a Spring bean: SecurityConfig builds it into the app chain, and a
 * bean would also be registered as a servlet filter and run twice.
 */
public final class BearerTokenFilter extends OncePerRequestFilter {

  private static final String BEARER = "Bearer ";
  private static final String TOKEN_START = "ek_";

  /** The routes a token may reach. The prefixes end in a slash, so a longer name does not match. */
  private static final List<String> ALLOWED_PREFIXES =
      List.of("/api/v1/projects/", "/api/v1/runs/", "/api/v1/versions/", "/api/v1/publish-jobs/");

  private static final long NANOS_PER_SECOND = 1_000_000_000L;

  private final TokenAuthenticator authenticator;
  private final FeatureFlags featureFlags;
  private final TokenRateLimiter rateLimiter;

  public BearerTokenFilter(
      TokenAuthenticator authenticator, FeatureFlags featureFlags, TokenRateLimiter rateLimiter) {
    this.authenticator = authenticator;
    this.featureFlags = featureFlags;
    this.rateLimiter = rateLimiter;
  }

  /**
   * True when the Authorization header carries an API token: its first ten characters are {@code
   * Bearer ek_}, with the scheme in any case. Other bearer values are not tokens.
   */
  public static boolean isTokenRequest(HttpServletRequest request) {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    return header != null
        && header.regionMatches(true, 0, BEARER, 0, BEARER.length())
        && header.startsWith(TOKEN_START, BEARER.length());
  }

  /**
   * An SSE stream completes through an async dispatch, which carries no session. The token is
   * checked again there, so a token revoked mid-stream is noticed.
   */
  @Override
  protected boolean shouldNotFilterAsyncDispatch() {
    return false;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (!isTokenRequest(request)) {
      chain.doFilter(request, response);
      return;
    }
    String plaintext = request.getHeader(HttpHeaders.AUTHORIZATION).substring(BEARER.length());
    Optional<TokenPrincipal> authenticated = authenticator.authenticate(plaintext);
    if (authenticated.isEmpty()) {
      reject(response, 401, UNAUTHENTICATED_BODY);
      return;
    }
    TokenPrincipal token = authenticated.get();
    if (!featureFlags.isEnabled(FeatureFlag.API_TOKENS, token.orgId())) {
      reject(response, 404, NOT_FOUND_BODY);
      return;
    }
    // The async dispatch of an SSE stream is the same request, so it takes no token from the bucket
    // and does not write last_used_at again.
    boolean initialDispatch = request.getDispatcherType() != DispatcherType.ASYNC;
    if (initialDispatch) {
      Optional<Duration> wait = rateLimiter.tryConsume(token.tokenId());
      if (wait.isPresent()) {
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds(wait.get())));
        reject(response, 429, SecurityProblems.RATE_LIMITED_BODY);
        return;
      }
    }
    if (!isAllowedPath(request)) {
      reject(response, 403, FORBIDDEN_BODY);
      return;
    }
    if (initialDispatch) {
      authenticator.recordUse(token.tokenId());
    }
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(new TokenAuthentication(token));
    SecurityContextHolder.setContext(context);
    try (var actor = AuditActorContext.open(AuditActorType.TOKEN, token.tokenId())) {
      chain.doFilter(request, response);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  /**
   * Matches the path inside the application: the request URI minus the context path. A client's
   * X-Forwarded-Prefix becomes part of the raw URI and the context path, but routing ignores it, so
   * it must not open a route.
   */
  private static boolean isAllowedPath(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String contextPath = request.getContextPath();
    if (!uri.startsWith(contextPath)) {
      return false;
    }
    String path = uri.substring(contextPath.length());
    return ALLOWED_PREFIXES.stream().anyMatch(path::startsWith);
  }

  /** The Retry-After value: whole seconds, rounded up, and never less than one. */
  static long retryAfterSeconds(Duration wait) {
    long seconds = (wait.toNanos() + NANOS_PER_SECOND - 1) / NANOS_PER_SECOND;
    return Math.max(1L, seconds);
  }

  /**
   * Answers a rejected request. A response that is already committed, an SSE stream on its async
   * dispatch, gets nothing more, so the stream is not corrupted.
   */
  private static void reject(HttpServletResponse response, int status, String body)
      throws IOException {
    if (!response.isCommitted()) {
      SecurityProblems.write(response, status, body);
    }
  }
}
