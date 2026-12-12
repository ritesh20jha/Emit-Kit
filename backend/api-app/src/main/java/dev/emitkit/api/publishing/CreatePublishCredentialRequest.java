package dev.emitkit.api.publishing;

import dev.emitkit.domain.PublishRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * The body of a create.
 *
 * <p>{@code metadata} and {@code secret} are raw {@link JsonNode}s, not typed fields. A value of
 * the wrong type is then rejected by the service with a message that names the field and never
 * echoes the value. {@code toString()} is overridden to hide {@code secret}: Spring MVC logs every
 * request body with {@code toString()} (in full at TRACE), so the default would leak the token.
 *
 * @param registry the registry the credential authenticates against; required
 * @param name the unique name of the credential in its org, 1 to 100 characters
 * @param metadata the non-secret settings as a JSON object; {@code null} means {@code {}}
 * @param secret the secret bundle, shaped per registry
 */
public record CreatePublishCredentialRequest(
    @Schema(requiredMode = RequiredMode.REQUIRED) PublishRegistry registry,
    @Schema(requiredMode = RequiredMode.REQUIRED) String name,
    @Schema(
            implementation = Object.class,
            types = {"object", "null"})
        @Nullable JsonNode metadata,
    @Schema(
            requiredMode = RequiredMode.REQUIRED,
            implementation = Object.class,
            types = {"object"})
        JsonNode secret) {

  /** Hides the secret bundle, so a logged request never shows a token or key. */
  @Override
  public String toString() {
    return "CreatePublishCredentialRequest[registry="
        + registry
        + ", name="
        + name
        + ", metadata="
        + metadata
        + ", secret=***]";
  }
}
