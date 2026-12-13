package dev.emitkit.api.tokens;

import com.fasterxml.jackson.annotation.JsonValue;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;

/**
 * Permissions an API token can carry. The wire name is the string used in requests and responses,
 * such as {@code runs:trigger}. Parsing is an exact, case-sensitive match.
 */
public enum TokenScope {
  RUNS_TRIGGER("runs:trigger"),
  RUNS_READ("runs:read"),
  SPECS_READ("specs:read"),
  SPECS_WRITE("specs:write"),
  VERSIONS_READ("versions:read");

  private final String wireName;

  TokenScope(String wireName) {
    this.wireName = wireName;
  }

  /** The wire value of this scope, as it appears in JSON. */
  @JsonValue
  public String wireName() {
    return wireName;
  }

  /**
   * Parses a wire value into a scope.
   *
   * @param value the wire name, such as {@code runs:read}
   * @return the matching scope
   * @throws AppException with {@link ErrorCode#VALIDATION_FAILED} if no scope has that wire name
   */
  public static TokenScope fromWire(String value) {
    for (TokenScope scope : values()) {
      if (scope.wireName.equals(value)) {
        return scope;
      }
    }
    throw new AppException(ErrorCode.VALIDATION_FAILED, "unknown scope: " + value);
  }
}
