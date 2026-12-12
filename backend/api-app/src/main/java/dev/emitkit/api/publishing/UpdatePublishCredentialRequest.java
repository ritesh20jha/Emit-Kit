package dev.emitkit.api.publishing;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * The body of an update. Every field is optional. {@code registry} is accepted only so that a
 * present value can be refused: a credential's registry cannot change.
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
        @Nullable JsonNode secret) {}
