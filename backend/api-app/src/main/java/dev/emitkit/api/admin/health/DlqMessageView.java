package dev.emitkit.api.admin.health;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One dead-lettered message as the operator sees it.
 *
 * @param messageId the AMQP message id, or the start of the payload's SHA-256 when none is set
 * @param runId the {@code runId} of a JSON object payload, or {@code null}
 * @param jobId the {@code jobId} of a JSON object payload, or {@code null}
 * @param deathReason the reason of the first death, or {@code null} when it was never dead-lettered
 * @param deathCount the sum of the death counts, or 0
 * @param exchange the exchange the message was last published to
 * @param routingKey the routing key the message was last published with
 * @param headers every header except {@code x-death}, as text; headers with no value are left out
 */
public record DlqMessageView(
    @Schema(requiredMode = REQUIRED) String messageId,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String runId,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String jobId,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String deathReason,
    @Schema(requiredMode = REQUIRED) long deathCount,
    @Schema(requiredMode = REQUIRED) String exchange,
    @Schema(requiredMode = REQUIRED) String routingKey,
    @Schema(requiredMode = REQUIRED) Map<String, String> headers) {}
