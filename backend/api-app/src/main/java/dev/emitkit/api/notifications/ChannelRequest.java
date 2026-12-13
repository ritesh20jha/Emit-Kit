package dev.emitkit.api.notifications;

import dev.emitkit.domain.NotificationChannelKind;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/**
 * The body of a create. {@code target} is validated for {@code kind}: a comma-separated address
 * list for EMAIL, an https webhook URL for SLACK and DISCORD. {@code enabled} defaults to true.
 *
 * <p>{@code toString()} hides {@code target}: a webhook URL is a secret, and Spring MVC logs
 * request bodies with {@code toString()} at TRACE.
 *
 * @param kind the delivery kind; required
 * @param name the display name, 1 to 255 characters
 * @param target the address list or webhook URL; required
 * @param enabled whether delivery is on; {@code null} means true
 */
public record ChannelRequest(
    @Schema(requiredMode = RequiredMode.REQUIRED) @NotNull NotificationChannelKind kind,
    @Schema(requiredMode = RequiredMode.REQUIRED) @NotBlank @Size(max = 255) String name,
    @Schema(requiredMode = RequiredMode.REQUIRED) @NotBlank String target,
    @Schema(types = {"boolean", "null"}) @Nullable Boolean enabled) {

  @Override
  public String toString() {
    return "ChannelRequest[kind="
        + kind
        + ", name="
        + name
        + ", target=***, enabled="
        + enabled
        + "]";
  }
}
