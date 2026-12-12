package dev.emitkit.api.notifications;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.NotificationChannelKind;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A notification channel as the API returns it. {@code target} is masked: an EMAIL channel shows
 * its address list, a SLACK or DISCORD channel shows only {@code host/…}, never the webhook URL.
 *
 * @param id the channel's ULID
 * @param kind where it delivers
 * @param name the display name
 * @param enabled whether delivery is on
 * @param target the masked target
 * @param lastError the last delivery error, or {@code null}
 * @param lastErrorAt when the last delivery error happened, or {@code null}
 * @param createdAt when the channel was created
 */
public record ChannelResponse(
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(requiredMode = REQUIRED) NotificationChannelKind kind,
    @Schema(requiredMode = REQUIRED) String name,
    @Schema(requiredMode = REQUIRED) boolean enabled,
    @Schema(requiredMode = REQUIRED) String target,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String lastError,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable Instant lastErrorAt,
    @Schema(requiredMode = REQUIRED) Instant createdAt) {}
