package dev.emitkit.api.auth;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;

/**
 * The Problem Details bodies the security chain answers with. The 401 body is the same for every
 * cause, so a client cannot tell a wrong secret from a revoked token.
 */
public final class SecurityProblems {

  public static final String UNAUTHENTICATED_BODY =
      "{\"type\":\"https://emitkit.dev/errors/UNAUTHENTICATED\",\"title\":\"Unauthorized\","
          + "\"status\":401,\"detail\":\"Authentication is required.\",\"code\":\"UNAUTHENTICATED\"}";
  public static final String FORBIDDEN_BODY =
      "{\"type\":\"https://emitkit.dev/errors/FORBIDDEN\",\"title\":\"Forbidden\","
          + "\"status\":403,\"detail\":\"Access denied.\",\"code\":\"FORBIDDEN\"}";
  public static final String RATE_LIMITED_BODY =
      "{\"type\":\"https://emitkit.dev/errors/RATE_LIMITED\",\"title\":\"Too Many Requests\","
          + "\"status\":429,\"detail\":\"Rate limit exceeded.\",\"code\":\"RATE_LIMITED\"}";
  public static final String INTERNAL_BODY =
      "{\"type\":\"https://emitkit.dev/errors/INTERNAL\",\"title\":\"Internal Server Error\","
          + "\"status\":500,\"detail\":\"An unexpected error occurred.\",\"code\":\"INTERNAL\"}";
  public static final String NOT_FOUND_BODY =
      "{\"type\":\"https://emitkit.dev/errors/NOT_FOUND\",\"title\":\"Not Found\","
          + "\"status\":404,\"detail\":\"Not found.\",\"code\":\"NOT_FOUND\"}";

  private SecurityProblems() {}

  /** Writes a Problem Details body with the given status. */
  public static void write(HttpServletResponse response, int status, String body)
      throws IOException {
    response.setStatus(status);
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.getWriter().write(body);
  }
}
