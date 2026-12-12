package dev.emitkit.api.tokens;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The body of {@code POST /api/v1/orgs/{orgId}/tokens}. Scope names are checked by {@link
 * TokenScope#fromWire} in the service, so an unknown scope is a VALIDATION_FAILED error.
 *
 * @param name the human label, 1 to 80 characters
 * @param scopes the wire names of the granted scopes, at least one
 * @param expiresAt when the token stops working, or {@code null} for no expiry; must be in the
 *     future
 */
public record CreateTokenRequest(
    @NotBlank @Size(min = 1, max = 80) String name,
    @NotEmpty List<String> scopes,
    @Future @Schema(types = {"string", "null"}) @Nullable Instant expiresAt) {}
