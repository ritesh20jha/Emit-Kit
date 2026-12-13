package dev.emitkit.api.notifications;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * The body of a PATCH. Every field is optional; an absent field is left unchanged. {@code kind} is
 * not a field, because a channel's kind cannot change.
 *
 * <p>{@code toString()} hides {@code target}, as {@link ChannelRequest} does.
 *
 * @param name the new display name, 1 to 255 characters when present
 * @param target the new address list or webhook URL, validated for the channel's kind
 * @param enabled the new delivery switch
 */
public record ChannelPatchRequest(
    @Schema(types = {"string", "null"}) @Size(max = 255) @Nullable String name,
    @Schema(types = {"string", "null"}) @Nullable String target,
    @Schema(types = {"boolean", "null"}) @Nullable Boolean enabled) {

  /**
   * Builds the request from the JSON body. The binder ignores unknown fields, so
   * {@code @JsonIgnoreProperties(ignoreUnknown = false)} would not refuse a {@code kind}; the
   * factory takes the field only to refuse it. The refusal surfaces as an unreadable body, which
   * answers 400 VALIDATION_FAILED.
   */
  @JsonCreator
  static ChannelPatchRequest fromJson(
      @JsonProperty("name") String name,
      @JsonProperty("target") String target,
      @JsonProperty("enabled") Boolean enabled,
      @Schema(hidden = true) @JsonProperty("kind") JsonNode kind) {
    if (kind != null) {
      throw new IllegalArgumentException("kind cannot be changed");
    }
    return new ChannelPatchRequest(name, target, enabled);
  }

  /** The names of the fields the body sets, sorted. Only names are audited, never values. */
  public List<String> changedFields() {
    List<String> fields = new ArrayList<>();
    if (enabled != null) {
      fields.add("enabled");
    }
    if (name != null) {
      fields.add("name");
    }
    if (target != null) {
      fields.add("target");
    }
    return fields;
  }

  @Override
  public String toString() {
    return "ChannelPatchRequest[name="
        + name
        + ", target="
        + (target == null ? "null" : "***")
        + ", enabled="
        + enabled
        + "]";
  }
}
