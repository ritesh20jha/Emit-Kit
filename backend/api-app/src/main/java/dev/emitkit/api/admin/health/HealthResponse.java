package dev.emitkit.api.admin.health;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * The platform health page: RabbitMQ queue depths, the live workers, the sandbox slots they hold
 * and the GitHub quotas that are closest to empty. Read by platform admins only.
 */
public record HealthResponse(
    @Schema(requiredMode = REQUIRED) RabbitmqView rabbitmq,
    @Schema(requiredMode = REQUIRED) List<WorkerView> workers,
    @Schema(requiredMode = REQUIRED) SandboxTotals sandbox,
    @Schema(requiredMode = REQUIRED) List<QuotaView> github) {

  /** {@code available} is false when any queue could not be read; then {@code queues} is empty. */
  public record RabbitmqView(
      @Schema(requiredMode = REQUIRED) boolean available,
      @Schema(requiredMode = REQUIRED) List<QueueView> queues) {}

  /** One queue: its ready message count and its consumer count. */
  public record QueueView(
      @Schema(requiredMode = REQUIRED) String name,
      @Schema(requiredMode = REQUIRED) long messages,
      @Schema(requiredMode = REQUIRED) int consumers) {}

  /** One live worker, as its last heartbeat described it. */
  public record WorkerView(
      @Schema(requiredMode = REQUIRED) String instanceId,
      @Schema(requiredMode = REQUIRED) String host,
      @Schema(requiredMode = REQUIRED) Instant startedAt,
      @Schema(requiredMode = REQUIRED) Instant heartbeatAt,
      @Schema(requiredMode = REQUIRED) List<String> inFlightRunIds,
      @Schema(requiredMode = REQUIRED) int sandboxSlotsUsed,
      @Schema(requiredMode = REQUIRED) int sandboxSlotsTotal,
      @Schema(requiredMode = REQUIRED) int checksWaitingForSlot) {}

  /** Sandbox slots summed over every live worker. */
  public record SandboxTotals(
      @Schema(requiredMode = REQUIRED) int used,
      @Schema(requiredMode = REQUIRED) int total,
      @Schema(requiredMode = REQUIRED) int waiting) {}

  /** One GitHub quota reading, keyed by the user whose token made the call. */
  public record QuotaView(
      @Schema(requiredMode = REQUIRED) String userId,
      @Schema(requiredMode = REQUIRED) int remaining,
      @Schema(requiredMode = REQUIRED) Instant resetAt) {}
}
