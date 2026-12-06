package dev.emitkit.api.audit;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.jspecify.annotations.Nullable;

/**
 * The filters of one audit query. A null filter matches every row. The text filters are exact
 * matches; {@code from} is inclusive and {@code to} is exclusive, both on {@code created_at}.
 */
public record AuditQuery(
    @Nullable String actor,
    @Nullable String action,
    @Nullable String targetType,
    @Nullable String targetId,
    @Nullable Instant from,
    @Nullable Instant to) {

  /**
   * Builds a query from the raw request values.
   *
   * @throws AppException VALIDATION_FAILED when {@code from} or {@code to} is not an ISO-8601
   *     instant, or when {@code from} is later than {@code to}
   */
  public static AuditQuery of(
      @Nullable String actor,
      @Nullable String action,
      @Nullable String targetType,
      @Nullable String targetId,
      @Nullable String from,
      @Nullable String to) {
    Instant fromInstant = parseInstant(from, "from");
    Instant toInstant = parseInstant(to, "to");
    if (fromInstant != null && toInstant != null && fromInstant.isAfter(toInstant)) {
      throw new AppException(ErrorCode.VALIDATION_FAILED, "from must not be later than to");
    }
    return new AuditQuery(
        blankToNull(actor),
        blankToNull(action),
        blankToNull(targetType),
        blankToNull(targetId),
        fromInstant,
        toInstant);
  }

  /** A blank request value (empty or whitespace only) counts as not supplied. */
  static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private static @Nullable Instant parseInstant(@Nullable String value, String name) {
    String text = blankToNull(value);
    if (text == null) {
      return null;
    }
    try {
      return Instant.parse(text);
    } catch (DateTimeParseException e) {
      throw new AppException(
          ErrorCode.VALIDATION_FAILED,
          name + " must be an ISO-8601 instant, such as 2026-12-01T00:00:00Z");
    }
  }
}
