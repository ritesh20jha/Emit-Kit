package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One project's generation runs on one UTC day, rolled up. Maps to {@code run_daily_stats}. Rows
 * are written by the analytics rollup with a native upsert, so this entity is read-only.
 */
@Entity
@Table(name = "run_daily_stats")
public class RunDailyStat {

  @EmbeddedId private RunDailyStatKey key;

  @Column(name = "org_id", nullable = false, length = 26)
  private String orgId;

  /** Run status name to count. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "status_counts", nullable = false)
  private Map<String, Integer> statusCounts;

  /** Median duration of the finished runs in ms, or null when there are none. */
  @Column(name = "p50_ms")
  private Long p50Ms;

  /** 95th percentile duration of the finished runs in ms, or null when there are none. */
  @Column(name = "p95_ms")
  private Long p95Ms;

  /** Step name to the 95th percentile of its finished, successful durations in ms. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "step_p95", nullable = false)
  private Map<String, Long> stepP95;

  @Column(name = "breaking_count", nullable = false)
  private int breakingCount;

  @Column(name = "versions_released", nullable = false)
  private int versionsReleased;

  @Column(name = "computed_at", nullable = false)
  private Instant computedAt;

  protected RunDailyStat() {}

  public RunDailyStatKey getKey() {
    return key;
  }

  public String getOrgId() {
    return orgId;
  }

  public Map<String, Integer> getStatusCounts() {
    return statusCounts;
  }

  public Long getP50Ms() {
    return p50Ms;
  }

  public Long getP95Ms() {
    return p95Ms;
  }

  public Map<String, Long> getStepP95() {
    return stepP95;
  }

  public int getBreakingCount() {
    return breakingCount;
  }

  public int getVersionsReleased() {
    return versionsReleased;
  }

  public Instant getComputedAt() {
    return computedAt;
  }
}
