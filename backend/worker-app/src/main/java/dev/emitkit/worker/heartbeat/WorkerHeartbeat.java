package dev.emitkit.worker.heartbeat;

import dev.emitkit.worker.pipeline.CancellationRegistry;
import dev.emitkit.worker.sandbox.SandboxSlotSnapshot;
import dev.emitkit.worker.sandbox.SandboxSlots;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes this worker's state to {@code emitkit:workers:{instanceId}} every ten seconds. The key
 * expires thirty seconds after the last write, so a stopped worker drops out of the list by itself.
 * A failed write is logged and skipped: the heartbeat never fails the worker.
 */
@Component
@ConditionalOnProperty(
    prefix = "emitkit.worker.heartbeat",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
public class WorkerHeartbeat {

  static final String KEY_PREFIX = "emitkit:workers:";
  static final Duration TTL = Duration.ofSeconds(30);

  private static final Logger LOG = LoggerFactory.getLogger(WorkerHeartbeat.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final StringRedisTemplate redis;
  private final WorkerInstanceId instance;
  private final ObjectProvider<CancellationRegistry> registry;
  private final ObjectProvider<SandboxSlots> slots;

  public WorkerHeartbeat(
      StringRedisTemplate redis,
      WorkerInstanceId instance,
      ObjectProvider<CancellationRegistry> registry,
      ObjectProvider<SandboxSlots> slots) {
    this.redis = redis;
    this.instance = instance;
    this.registry = registry;
    this.slots = slots;
  }

  @Scheduled(fixedRate = 10_000)
  public void beat() {
    String id = instance.value();
    try {
      String json = JSON.writeValueAsString(payload());
      redis.opsForValue().set(KEY_PREFIX + id, json, TTL);
    } catch (DataAccessException e) {
      LOG.warn(
          "worker {}: heartbeat not written ({}: {})", id, e.getClass().getName(), e.getMessage());
    }
  }

  private HeartbeatPayload payload() {
    SandboxSlots sandbox = slots.getIfAvailable();
    SandboxSlotSnapshot sandboxSlots =
        sandbox == null ? new SandboxSlotSnapshot(0, 0, 0) : sandbox.snapshot();
    CancellationRegistry runs = registry.getIfAvailable();
    List<String> inFlight = runs == null ? List.of() : List.copyOf(runs.activeRunIds());
    return new HeartbeatPayload(
        instance.value(),
        instance.host(),
        instance.startedAt(),
        Instant.now().truncatedTo(ChronoUnit.SECONDS),
        inFlight,
        sandboxSlots.used(),
        sandboxSlots.total(),
        sandboxSlots.waiting());
  }

  /** The JSON the API side reads. The field names are a contract: change them only with it. */
  record HeartbeatPayload(
      String instanceId,
      String host,
      Instant startedAt,
      Instant heartbeatAt,
      List<String> inFlightRunIds,
      int sandboxSlotsUsed,
      int sandboxSlotsTotal,
      int checksWaitingForSlot) {}
}
