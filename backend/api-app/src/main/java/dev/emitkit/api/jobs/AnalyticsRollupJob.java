package dev.emitkit.api.jobs;

import dev.emitkit.api.analytics.AnalyticsRollupService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Nightly analytics rollup (ANL-02). Rolls up yesterday and the day before, in UTC. A run created
 * late yesterday can still finish after 00:15, so the day before is recomputed; the upsert makes
 * that harmless.
 */
@Component
public class AnalyticsRollupJob {

  private static final Logger LOG = LoggerFactory.getLogger(AnalyticsRollupJob.class);

  private final AnalyticsRollupService rollup;
  private final Clock clock;

  AnalyticsRollupJob(AnalyticsRollupService rollup, Clock clock) {
    this.rollup = rollup;
    this.clock = clock;
  }

  @Scheduled(cron = "0 15 0 * * *", zone = "UTC")
  @SchedulerLock(name = "analytics-rollup", lockAtMostFor = "PT30M")
  public void run() {
    LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
    LocalDate yesterday = today.minusDays(1);
    LocalDate dayBefore = today.minusDays(2);
    int yesterdayRows = rollup.rollupDay(yesterday);
    int dayBeforeRows = rollup.rollupDay(dayBefore);
    LOG.info(
        "analytics rollup wrote {} rows for {} and {} rows for {}",
        yesterdayRows,
        yesterday,
        dayBeforeRows,
        dayBefore);
  }
}
