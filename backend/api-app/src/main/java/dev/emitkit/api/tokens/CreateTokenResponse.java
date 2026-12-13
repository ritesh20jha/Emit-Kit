package dev.emitkit.api.tokens;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The 201 body of a token create. {@code token} is the only place the plaintext appears, so {@link
 * #toString()} leaves it out.
 *
 * @param token the full plaintext token, shown once
 * @param id the token's ULID
 * @param name the human label
 * @param prefix the 8-character lookup prefix embedded in the token
 * @param scopes the wire names of the granted scopes, de-duplicated in request order
 * @param createdAt when the token was created
 * @param expiresAt when the token stops working, or null for no expiry
 */
public record CreateTokenResponse(
    @Schema(requiredMode = REQUIRED) String token,
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(requiredMode = REQUIRED) String name,
    @Schema(requiredMode = REQUIRED) String prefix,
    @Schema(requiredMode = REQUIRED) List<String> scopes,
    @Schema(requiredMode = REQUIRED) Instant createdAt,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable Instant expiresAt) {

  @Override
  public String toString() {
    return "CreateTokenResponse[id="
        + id
        + ", name="
        + name
        + ", prefix="
        + prefix
        + ", scopes="
        + scopes
        + ", createdAt="
        + createdAt
        + ", expiresAt="
        + expiresAt
        + ", token=<redacted>]";
  }
}
