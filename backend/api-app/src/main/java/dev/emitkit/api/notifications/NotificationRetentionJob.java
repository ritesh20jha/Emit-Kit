package dev.emitkit.api.notifications;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Nightly retention of the in-app feed: rows older than 30 days are deleted. */
@Component
public class NotificationRetentionJob {

  private static final Logger LOG = LoggerFactory.getLogger(NotificationRetentionJob.class);

  private final NotificationFeedService feed;

  NotificationRetentionJob(NotificationFeedService feed) {
    this.feed = feed;
  }

  @Scheduled(cron = "0 15 3 * * *", zone = "UTC")
  @SchedulerLock(name = "notificationRetention", lockAtMostFor = "PT30M")
  public void run() {
    int deleted = feed.purgeOlderThan(Instant.now().minus(30, ChronoUnit.DAYS));
    LOG.info("notification retention deleted {} feed rows", deleted);
  }
}
