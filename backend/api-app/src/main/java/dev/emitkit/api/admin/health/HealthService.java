package dev.emitkit.api.admin.health;

import dev.emitkit.api.admin.health.HealthResponse.QueueView;
import dev.emitkit.api.admin.health.HealthResponse.QuotaView;
import dev.emitkit.api.admin.health.HealthResponse.RabbitmqView;
import dev.emitkit.api.admin.health.HealthResponse.SandboxTotals;
import dev.emitkit.api.admin.health.HealthResponse.WorkerView;
import dev.emitkit.api.admin.health.QueueStatsReader.QueueStats;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.vcs.RateLimit;
import dev.emitkit.vcs.ratelimit.RateLimitStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Assembles the platform health page. Each section is read on its own: a RabbitMQ failure or
 * timeout marks only the queues unavailable, and the workers and quotas still answer.
 */
@Service
public class HealthService {

  private static final Logger LOG = LoggerFactory.getLogger(HealthService.class);
  private static final int MOST_CONSTRAINED_QUOTAS = 5;

  private final QueueStatsReader queues;
  private final WorkerHeartbeatReader workers;
  private final RateLimitStore rateLimits;

  public HealthService(
      QueueStatsReader queues, WorkerHeartbeatReader workers, RateLimitStore rateLimits) {
    this.queues = queues;
    this.workers = workers;
    this.rateLimits = rateLimits;
  }

  public HealthResponse health() {
    List<WorkerView> live = workers.read();
    return new HealthResponse(rabbitmq(), live, sandbox(live), github());
  }

  /** The jobs queue, the retry queues in attempt order, then the DLQ. Read within 2 seconds. */
  private RabbitmqView rabbitmq() {
    try {
      List<QueueView> stats =
          CompletableFuture.supplyAsync(this::readQueues).orTimeout(2, TimeUnit.SECONDS).join();
      return new RabbitmqView(true, stats);
    } catch (RuntimeException e) {
      LOG.warn("RabbitMQ queue stats unavailable: {}", rootCause(e).toString());
      return new RabbitmqView(false, List.of());
    }
  }

  private List<QueueView> readQueues() {
    List<String> names = new ArrayList<>();
    names.add(Queues.JOBS_QUEUE);
    names.addAll(Queues.RETRY_QUEUES);
    names.add(Queues.DLQ);
    return names.stream().map(queues::read).map(HealthService::toView).toList();
  }

  /** The innermost cause, which names the broker's reason (a 404 channel close, a timeout). */
  private static Throwable rootCause(Throwable e) {
    Throwable root = e;
    while (root.getCause() != null && root.getCause() != root) {
      root = root.getCause();
    }
    return root;
  }

  private static QueueView toView(QueueStats stats) {
    return new QueueView(stats.name(), stats.messages(), stats.consumers());
  }

  private static SandboxTotals sandbox(List<WorkerView> live) {
    int used = 0;
    int total = 0;
    int waiting = 0;
    for (WorkerView worker : live) {
      used += worker.sandboxSlotsUsed();
      total += worker.sandboxSlotsTotal();
      waiting += worker.checksWaitingForSlot();
    }
    return new SandboxTotals(used, total, waiting);
  }

  /** The five readings with the least quota left, fewest remaining first. */
  private List<QuotaView> github() {
    Map<String, RateLimit> readings = rateLimits.all();
    return readings.entrySet().stream()
        .sorted(Comparator.comparingInt(entry -> entry.getValue().remaining()))
        .limit(MOST_CONSTRAINED_QUOTAS)
        .map(entry ->
            new QuotaView(entry.getKey(), entry.getValue().remaining(), entry.getValue().resetAt()))
        .toList();
  }
}
