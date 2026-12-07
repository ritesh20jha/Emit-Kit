package dev.emitkit.api.schedules;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.scheduling.support.CronExpression;

/**
 * Pure cron helpers for run schedules: normalizes 5- and 6-field expressions to Spring's 6-field
 * form, validates the zone, computes upcoming fire times and enforces the one-hour minimum gap.
 */
final class CronSchedule {

  private static final Duration MIN_INTERVAL = Duration.ofHours(1);
  private static final int INTERVAL_SAMPLE = 25;

  private CronSchedule() {}

  /** Returns the 6-field form of a 5-field (seconds = 0) or 6-field cron expression. */
  static String normalize(String cron) {
    if (cron == null || cron.isBlank()) {
      throw invalid("cron is required");
    }
    String[] fields = cron.trim().split("\\s+");
    String cron6;
    if (fields.length == 5) {
      cron6 = "0 " + String.join(" ", fields);
    } else if (fields.length == 6) {
      cron6 = String.join(" ", fields);
    } else {
      throw invalid("cron must have 5 or 6 fields");
    }
    parse(cron6);
    return cron6;
  }

  /** Resolves an IANA zone id. */
  static ZoneId zone(String timezone) {
    if (timezone == null || timezone.isBlank()) {
      throw invalid("timezone is required");
    }
    try {
      return ZoneId.of(timezone);
    } catch (DateTimeException e) {
      throw invalid("unknown timezone: " + timezone);
    }
  }

  /** The next {@code count} fire times strictly after {@code after}, in the given zone. */
  static List<Instant> nextFires(String cron6, ZoneId zone, Instant after, int count) {
    CronExpression expr = parse(cron6);
    List<Instant> fires = new ArrayList<>(count);
    ZonedDateTime cursor = after.atZone(zone);
    for (int i = 0; i < count; i++) {
      cursor = expr.next(cursor);
      if (cursor == null) {
        throw invalid("the schedule never fires");
      }
      fires.add(cursor.toInstant());
    }
    return fires;
  }

  /**
   * Rejects the expression when two neighbouring fire times among the next 25 are less than one
   * hour apart. Gaps are measured between instants, so DST shifts in the zone do not count.
   */
  static void checkMinimumInterval(String cron6, ZoneId zone, Instant after) {
    List<Instant> fires = nextFires(cron6, zone, after, INTERVAL_SAMPLE);
    for (int i = 1; i < fires.size(); i++) {
      if (Duration.between(fires.get(i - 1), fires.get(i)).compareTo(MIN_INTERVAL) < 0) {
        throw invalid("a schedule runs at most once an hour");
      }
    }
  }

  private static CronExpression parse(String cron6) {
    try {
      return CronExpression.parse(cron6);
    } catch (IllegalArgumentException e) {
      throw invalid("invalid cron expression: " + cron6);
    }
  }

  private static AppException invalid(String detail) {
    return new AppException(ErrorCode.VALIDATION_FAILED, detail);
  }
}
