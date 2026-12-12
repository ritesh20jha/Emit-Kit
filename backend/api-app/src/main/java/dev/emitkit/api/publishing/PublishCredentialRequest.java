package dev.emitkit.api.publishing;

import dev.emitkit.domain.PublishRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Bodies of the credential endpoints. {@code secret} and {@code metadata} arrive as raw JSON so
 * that a wrongly typed value is rejected by {@link PublishCredentialService} with a message that
 * names the field and never echoes the value; Jackson's own binding errors would quote it.
 */
public final class PublishCredentialRequest {

  private PublishCredentialRequest() {}

  /**
   * The body of a create.
   *
   * @param registry the registry the credential authenticates against; required
   * @param name the unique name of the credential in its org, 1 to 100 characters
   * @param metadata the non-secret settings as a JSON object; {@code null} means {@code {}}
   * @param secret the secret bundle, shaped per registry
   */
  public record Create(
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
          JsonNode secret) {}

  /**
   * The body of an update. Every field is optional. {@code registry} is accepted only so that a
   * present value can be refused: a credential's registry cannot change.
   *
   * @param registry must be absent; any present value, even {@code null}, is refused
   * @param name the new name
   * @param metadata replaces the whole settings object
   * @param secret replaces the whole secret bundle and sets {@code rotated_at}
   */
  public record Update(
      @Schema(hidden = true) @Nullable JsonNode registry,
      @Schema(types = {"string", "null"}) @Nullable String name,
      @Schema(
              implementation = Object.class,
              types = {"object", "null"})
          @Nullable JsonNode metadata,
      @Schema(
              implementation = Object.class,
              types = {"object", "null"})
          @Nullable JsonNode secret) {}
}
