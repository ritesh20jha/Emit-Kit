package dev.emitkit.vcs.ratelimit;

import dev.emitkit.vcs.RateLimit;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * The last quota reading per user. Implementations must be safe for concurrent use. A stored
 * reading has limit 0, meaning the limit is not tracked: only {@code remaining} and {@code resetAt}
 * are kept.
 */
public interface RateLimitStore {

  /** Records that {@code userId} has {@code remaining} requests left until {@code resetAt}. */
  void record(String userId, int remaining, Instant resetAt);

  /**
   * The last reading recorded for {@code userId}, with limit 0 (not tracked), or empty if none was
   * recorded.
   */
  Optional<RateLimit> get(String userId);

  /**
   * {@code Map<String, RateLimit>} of every stored reading keyed by user id. Redis implementation
   * uses SCAN {@code ratelimit:*} (count 100), skips every namespaced key, {@code
   * ratelimit:<namespace>:...} (TOK-02's {@code ratelimit:token:} bucket4j buckets and the lint
   * limiter's {@code ratelimit:lint:} counters share the {@code ratelimit:} prefix and are not
   * hashes), and reads each remaining key with {@code get}. Fails open to an empty map on {@code
   * DataAccessException}, with a WARN log. Not for hot paths.
   */
  Map<String, RateLimit> all();
}
