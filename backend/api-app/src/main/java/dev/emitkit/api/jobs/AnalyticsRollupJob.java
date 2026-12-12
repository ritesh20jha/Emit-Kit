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
 * Nightly analytics rollup (ANL-02). Re-rolls the last 7 complete UTC days. Runs can finish, or be
 * approved (AWAITING_APPROVAL never expires), days after they were created, so each night rewrites
 * the whole window; a missed night heals on the next one. Runs that finish more than 7 days after
 * creation need a backfill.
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
    LocalDate from = today.minusDays(7);
    LocalDate to = today.minusDays(1);
    int rows = rollup.rollupRange(from, to);
    LOG.info("analytics rollup wrote {} rows for {} to {}", rows, from, to);
  }
}
