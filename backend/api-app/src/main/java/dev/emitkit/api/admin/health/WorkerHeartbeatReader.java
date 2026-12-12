package dev.emitkit.api.admin.health;

import dev.emitkit.api.admin.health.HealthResponse.WorkerView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Lists the workers whose heartbeat key is still alive. The worker writes {@code
 * emitkit:workers:{instanceId}} every ten seconds with a thirty-second TTL.
 */
@Component
public class WorkerHeartbeatReader {

  private static final Logger LOG = LoggerFactory.getLogger(WorkerHeartbeatReader.class);
  private static final String KEY_PATTERN = "emitkit:workers:*";

  private final StringRedisTemplate redis;
  private final JsonMapper json;

  public WorkerHeartbeatReader(StringRedisTemplate redis, JsonMapper json) {
    this.redis = redis;
    this.json = json;
  }

  /**
   * Every readable heartbeat, sorted by instance id. A key that expires between the scan and the
   * read is left out, and so is a value that is not a heartbeat.
   */
  public List<WorkerView> read() {
    List<String> keys = new ArrayList<>();
    try (Cursor<String> cursor =
        redis.scan(ScanOptions.scanOptions().match(KEY_PATTERN).count(100).build())) {
      cursor.forEachRemaining(keys::add);
    }

    List<WorkerView> workers = new ArrayList<>();
    for (String key : keys) {
      String value = redis.opsForValue().get(key);
      if (value == null) {
        continue;
      }
      try {
        WorkerView worker = json.readValue(value, WorkerView.class);
        if (worker == null || worker.instanceId() == null) {
          LOG.debug("skipping worker heartbeat without an instance id at {}", key);
          continue;
        }
        workers.add(worker);
      } catch (JacksonException e) {
        LOG.debug("skipping malformed worker heartbeat at {}", key, e);
      }
    }
    workers.sort(
        Comparator.comparing(
            WorkerView::instanceId, Comparator.nullsLast(Comparator.naturalOrder())));
    return workers;
  }
}
