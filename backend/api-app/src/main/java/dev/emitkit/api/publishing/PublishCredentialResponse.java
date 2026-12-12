package dev.emitkit.api.publishing;

import dev.emitkit.domain.PublishRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * A credential as the API returns it. The secret is never part of a response: {@code secretSet}
 * says only that a bundle is stored.
 *
 * @param id the credential's ULID
 * @param registry the registry it authenticates against
 * @param name the name, unique within the org
 * @param metadata the non-secret settings as a JSON object
 * @param secretSet always {@code true}; a credential always holds a secret
 * @param createdAt when it was created
 * @param rotatedAt when its secret was last replaced, or {@code null} if never
 */
public record PublishCredentialResponse(
    @Schema(requiredMode = RequiredMode.REQUIRED) String id,
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishRegistry registry,
    @Schema(requiredMode = RequiredMode.REQUIRED) String name,
    @Schema(
            requiredMode = RequiredMode.REQUIRED,
            implementation = Object.class,
            types = {"object"})
        JsonNode metadata,
    @Schema(requiredMode = RequiredMode.REQUIRED) boolean secretSet,
    @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
    @Schema(
            requiredMode = RequiredMode.REQUIRED,
            types = {"string", "null"})
        @Nullable Instant rotatedAt) {

  /** The body of a list: {@code {"credentials": [...]}}. */
  public record CredentialList(
      @Schema(requiredMode = RequiredMode.REQUIRED) List<PublishCredentialResponse> credentials) {}
}
