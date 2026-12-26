package dev.emitkit.api.admin.health;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * The first messages of a dead-letter queue, peeked without changing it.
 *
 * @param queue the queue that was peeked
 * @param truncated true when the queue held more messages than were listed
 * @param messages the peeked messages, in queue order
 */
public record DlqListResponse(
    @Schema(requiredMode = REQUIRED) String queue,
    @Schema(requiredMode = REQUIRED) boolean truncated,
    @Schema(requiredMode = REQUIRED) List<DlqMessageView> messages) {}
