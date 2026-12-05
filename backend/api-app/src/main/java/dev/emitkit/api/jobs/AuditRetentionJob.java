package dev.emitkit.api.jobs;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Nightly audit retention (AUD-01). Deletes audit rows older than 365 days through {@code
 * audit_events_purge()}, the only path that may delete from {@code audit_events}. The cutoff lives
 * in that function, so this job does not choose it.
 */
@Component
public class AuditRetentionJob {

  private static final Logger LOG = LoggerFactory.getLogger(AuditRetentionJob.class);

  private final JdbcClient jdbc;

  AuditRetentionJob(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Scheduled(cron = "0 30 3 * * *", zone = "UTC")
  @SchedulerLock(name = "audit-retention", lockAtMostFor = "PT30M")
  public void run() {
    long purged = jdbc.sql("select audit_events_purge()").query(Long.class).single();
    LOG.info("audit retention purged {} audit events", purged);
  }
}
