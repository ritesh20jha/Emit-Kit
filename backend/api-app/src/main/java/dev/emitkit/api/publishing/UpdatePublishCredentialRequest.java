package dev.emitkit.api.publishing;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * The body of an update. Every field is optional. {@code registry} is accepted only so that a
 * present value can be refused: a credential's registry cannot change.
 *
 * <p>{@code metadata} and {@code secret} are raw {@link JsonNode}s, not typed fields. A value of
 * the wrong type is then rejected by the service with a message that names the field and never
 * echoes the value. {@code toString()} is overridden to hide {@code secret}: Spring MVC logs every
 * request body with {@code toString()} (in full at TRACE), so the default would leak the token.
 *
 * @param registry must be absent; any present value, even {@code null}, is refused
 * @param name the new name
 * @param metadata replaces the whole settings object
 * @param secret replaces the whole secret bundle and sets {@code rotated_at}
 */
public record UpdatePublishCredentialRequest(
    @Schema(hidden = true) @Nullable JsonNode registry,
    @Schema(types = {"string", "null"}) @Nullable String name,
    @Schema(
            implementation = Object.class,
            types = {"object", "null"})
        @Nullable JsonNode metadata,
    @Schema(
            implementation = Object.class,
            types = {"object", "null"})
        @Nullable JsonNode secret) {

  /** Hides the secret bundle, so a logged request never shows a token or key. */
  @Override
  public String toString() {
    return "UpdatePublishCredentialRequest[registry="
        + registry
        + ", name="
        + name
        + ", metadata="
        + metadata
        + ", secret="
        + (secret == null ? "null" : "***")
        + "]";
  }
}
