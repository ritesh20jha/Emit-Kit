package dev.emitkit.worker.pipeline;

import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Tracks two sets of runs. Runs the runner has begun and not yet released, filled by {@link #begin}
 * and read by the heartbeat through {@link #activeRunIds}. Runs asked to stop, filled by {@link
 * #add} and checked against {@code cancel_requested} at most once every five seconds per run, so a
 * cancel sent to another worker still counts. A cancel request does not make a run active.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.worker.pipeline", name = "enabled", havingValue = "true")
public final class CancellationRegistry {

  static final Duration DB_RECHECK = Duration.ofSeconds(5);

  private final GenerationRunRepository runs;
  private final InstantSource clock;
  private final Set<String> cancelled = ConcurrentHashMap.newKeySet();
  private final Set<String> active = ConcurrentHashMap.newKeySet();
  private final Map<String, Instant> lastDbCheck = new ConcurrentHashMap<>();

  @Autowired
  public CancellationRegistry(GenerationRunRepository runs) {
    this(runs, InstantSource.system());
  }

  CancellationRegistry(GenerationRunRepository runs, InstantSource clock) {
    this.runs = runs;
    this.clock = clock;
  }

  /** Records that the run has been asked to stop. It does not make the run active. */
  public void add(String runId) {
    cancelled.add(runId);
  }

  /** Records that the runner has started working on the run. Pair it with {@link #release}. */
  public void begin(String runId) {
    active.add(runId);
  }

  /** The runs begun and not yet released. */
  public Set<String> activeRunIds() {
    return Set.copyOf(active);
  }

  /**
   * Throws {@link CancelledException} if the run has been asked to stop, either recorded here or
   * flagged in the database.
   */
  public void checkCancelled(String runId) {
    if (cancelled.contains(runId) || requestedInDatabase(runId)) {
      throw new CancelledException(runId);
    }
  }

  /** Forgets the run. The runner calls it when it stops working on the run. */
  public void release(String runId) {
    active.remove(runId);
    cancelled.remove(runId);
    lastDbCheck.remove(runId);
  }

  private boolean requestedInDatabase(String runId) {
    Instant now = clock.instant();
    Instant last = lastDbCheck.get(runId);
    if (last != null && Duration.between(last, now).compareTo(DB_RECHECK) < 0) {
      return false;
    }
    lastDbCheck.put(runId, now);
    boolean requested = runs.findById(runId).map(GenerationRun::isCancelRequested).orElse(false);
    if (requested) {
      cancelled.add(runId);
    }
    return requested;
  }
}
