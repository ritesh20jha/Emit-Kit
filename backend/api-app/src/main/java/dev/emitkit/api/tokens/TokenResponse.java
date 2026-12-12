package dev.emitkit.api.tokens;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * An API token as the admin endpoints show it. It never carries the hash or the plaintext; the
 * plaintext appears only in {@link CreateTokenResponse}.
 *
 * @param id the token's ULID
 * @param name the human label
 * @param prefix the 8-character lookup prefix embedded in the token
 * @param scopes the wire names of the granted scopes
 * @param createdBy the id of the user who created the token
 * @param createdAt when the token was created
 * @param lastUsedAt when the token last authenticated a request, or null
 * @param expiresAt when the token stops working, or null for no expiry
 */
public record TokenResponse(
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(requiredMode = REQUIRED) String name,
    @Schema(requiredMode = REQUIRED) String prefix,
    @Schema(requiredMode = REQUIRED) List<String> scopes,
    @Schema(requiredMode = REQUIRED) String createdBy,
    @Schema(requiredMode = REQUIRED) Instant createdAt,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable Instant lastUsedAt,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable Instant expiresAt) {}
