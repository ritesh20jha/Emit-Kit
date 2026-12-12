package dev.emitkit.common.error;

/**
 * Stable application error codes. Each code carries the HTTP status that the API's
 * ProblemDetailsAdvice uses when it renders the error.
 */
public enum ErrorCode {
  SPEC_CONFLICT(409),
  SPEC_NOT_FOUND(404),
  SPEC_TOO_LARGE(413),
  SPEC_INVALID(422),
  /** A spec URL refused by policy: scheme, blocked address, or a redirect to a blocked address. */
  SPEC_FETCH_BLOCKED(422),
  /** A spec URL that could not be fetched: DNS failure, timeout, I/O error, non-2xx status. */
  SPEC_FETCH_FAILED(502),
  /** A write to a spec source that is read-only, such as a spec fetched from a URL. */
  SPEC_READ_ONLY(409),
  LINT_FAILED(422),
  BREAKING_BLOCKED(422),
  GENERATOR_ERROR(500),
  CHECK_FAILED(422),
  TEMPLATE_LIMIT(422),
  SANDBOX_TIMEOUT(504),
  STORAGE_ERROR(503),
  VCS_CONFLICT(409),
  VCS_AUTH(401),
  VCS_RATE_LIMITED(429),
  SECRETS_UNAVAILABLE(503),
  /** Authentication of the caller failed. The SPA treats this as the end of the session. */
  UNAUTHENTICATED(401),
  FORBIDDEN(403),
  NOT_FOUND(404),
  VALIDATION_FAILED(400),
  CONFLICT(409),
  /** An invite that has expired or was already accepted. */
  GONE(410),
  RATE_LIMITED(429),
  NOT_IMPLEMENTED(501),
  INTERNAL(500);

  private final int httpStatus;

  ErrorCode(int httpStatus) {
    this.httpStatus = httpStatus;
  }

  /** The HTTP status code associated with this error. */
  public int httpStatus() {
    return httpStatus;
  }
}
