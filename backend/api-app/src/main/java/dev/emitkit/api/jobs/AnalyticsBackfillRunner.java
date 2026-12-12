package dev.emitkit.api.jobs;

import dev.emitkit.api.analytics.AnalyticsRollupService;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * One-off backfill (ANL-02). When {@code emitkit.analytics.backfill.from} is set, rolls up the UTC
 * days from it to {@code emitkit.analytics.backfill.to}, both inclusive, then the app keeps
 * running. Remove both properties after the run, or the backfill repeats on every start.
 *
 * <p>The backfill recomputes the days exactly from the run rows that exist now. A day whose runs
 * were deleted with a spec source (SRC-02) drops to what remains, or to no row at all, because the
 * stored rows of those days are replaced. Retention never deletes run rows, so this is an operator
 * note, not a guard.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.analytics.backfill", name = "from")
public class AnalyticsBackfillRunner implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(AnalyticsBackfillRunner.class);

  private final AnalyticsRollupService rollup;
  private final LocalDate from;
  private final LocalDate to;

  AnalyticsBackfillRunner(
      AnalyticsRollupService rollup,
      @Value("${emitkit.analytics.backfill.from}") String from,
      @Value("${emitkit.analytics.backfill.to:}") String to) {
    if (to == null || to.isBlank()) {
      throw new IllegalArgumentException(
          "emitkit.analytics.backfill.to is required when emitkit.analytics.backfill.from is set");
    }
    this.rollup = rollup;
    this.from = LocalDate.parse(from);
    this.to = LocalDate.parse(to);
    if (this.from.isAfter(this.to)) {
      throw new IllegalArgumentException(
          "emitkit.analytics.backfill.from ("
              + from
              + ") is after emitkit.analytics.backfill.to ("
              + to
              + ")");
    }
  }

  @Override
  public void run(ApplicationArguments args) {
    int rows = rollup.rollupRange(from, to);
    LOG.info("analytics backfill wrote {} rows for {} to {}", rows, from, to);
  }
}
