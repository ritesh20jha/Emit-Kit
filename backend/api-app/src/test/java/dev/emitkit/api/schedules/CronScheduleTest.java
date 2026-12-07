package dev.emitkit.api.schedules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CronScheduleTest {

  private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");

  @Test
  void fiveFieldPreset_isNormalizedToSixFields() {
    assertThat(CronSchedule.normalize("0 * * * *")).isEqualTo("0 0 * * * *");
  }

  @Test
  void sixFieldExpression_isKeptAsIs() {
    assertThat(CronSchedule.normalize("0 0 9 * * 1")).isEqualTo("0 0 9 * * 1");
  }

  @Test
  void fieldsAreSplitOnWhitespaceAndTrimmed() {
    assertThat(CronSchedule.normalize("  0   9 * * 1  ")).isEqualTo("0 0 9 * * 1");
  }

  @Test
  void wrongFieldCount_rejected() {
    assertThatThrownBy(() -> CronSchedule.normalize("* * *"))
        .isInstanceOf(AppException.class)
        .extracting(e -> ((AppException) e).code())
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void stringSpringRejects_rejected() {
    assertThatThrownBy(() -> CronSchedule.normalize("61 * * * *"))
        .isInstanceOf(AppException.class)
        .extracting(e -> ((AppException) e).code())
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void everyFiveMinutes_belowMinimumInterval_rejected() {
    String cron6 = CronSchedule.normalize("*/5 * * * *");
    assertThatThrownBy(() -> CronSchedule.checkMinimumInterval(cron6, ZoneId.of("UTC"), NOW))
        .isInstanceOf(AppException.class)
        .hasMessage("a schedule runs at most once an hour")
        .extracting(e -> ((AppException) e).code())
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void hourly_isAccepted() {
    String cron6 = CronSchedule.normalize("0 * * * *");
    CronSchedule.checkMinimumInterval(cron6, ZoneId.of("UTC"), NOW);
  }

  @Test
  void unknownZone_rejected() {
    assertThatThrownBy(() -> CronSchedule.zone("Mars/Olympus"))
        .isInstanceOf(AppException.class)
        .extracting(e -> ((AppException) e).code())
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"  "})
  void nullOrBlankCron_rejectedAsValidationFailed(String cron) {
    assertThatThrownBy(() -> CronSchedule.normalize(cron))
        .isInstanceOf(AppException.class)
        .hasMessage("cron is required")
        .extracting(e -> ((AppException) e).code())
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"  "})
  void nullOrBlankTimezone_rejectedAsValidationFailed(String timezone) {
    assertThatThrownBy(() -> CronSchedule.zone(timezone))
        .isInstanceOf(AppException.class)
        .hasMessage("timezone is required")
        .extracting(e -> ((AppException) e).code())
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void knownZone_isResolved() {
    assertThat(CronSchedule.zone("Europe/Berlin")).isEqualTo(ZoneId.of("Europe/Berlin"));
  }

  @Test
  void hourly_acrossDstChangeInEuropeBerlin_isAccepted() {
    String cron6 = CronSchedule.normalize("0 * * * *");
    CronSchedule.checkMinimumInterval(
        cron6, ZoneId.of("Europe/Berlin"), Instant.parse("2026-10-24T22:00:00Z"));
  }

  @Test
  void neverFiringExpression_rejected() {
    assertThatThrownBy(() -> CronSchedule.nextFires("0 0 0 30 2 *", ZoneId.of("UTC"), NOW, 5))
        .isInstanceOf(AppException.class)
        .hasMessage("the schedule never fires")
        .extracting(e -> ((AppException) e).code())
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void dailyAtNineBerlin_firesAt0800Utc_inWinter() {
    List<Instant> fires = CronSchedule.nextFires("0 0 9 * * *", ZoneId.of("Europe/Berlin"), NOW, 1);
    assertThat(fires).containsExactly(Instant.parse("2026-11-29T08:00:00Z"));
  }

  @Test
  void nextFires_dailyAtNine_fiveDatesFromAfter() {
    List<Instant> fires = CronSchedule.nextFires("0 0 9 * * *", ZoneId.of("UTC"), NOW, 5);
    assertThat(fires)
        .containsExactly(
            Instant.parse("2026-11-29T09:00:00Z"),
            Instant.parse("2026-11-30T09:00:00Z"),
            Instant.parse("2026-12-01T09:00:00Z"),
            Instant.parse("2026-12-02T09:00:00Z"),
            Instant.parse("2026-12-03T09:00:00Z"));
  }

  @Test
  void nextFires_isStrictlyAfter_whenAfterIsOnAFireTime() {
    List<Instant> fires =
        CronSchedule.nextFires(
            "0 0 9 * * *", ZoneId.of("UTC"), Instant.parse("2026-11-29T09:00:00Z"), 1);
    assertThat(fires).containsExactly(Instant.parse("2026-11-30T09:00:00Z"));
  }

  @Test
  void hourly_inLordHoweFallBack_fireTimesStrictlyIncrease() {
    // Lord Howe falls back by 30 minutes, so Spring's next() can return an instant that is not
    // after the cursor. The fire times must still strictly increase and never repeat.
    ZoneId lordHowe = ZoneId.of("Australia/Lord_Howe");
    Instant after = Instant.parse("2026-04-04T14:00:30Z");
    String cron6 = CronSchedule.normalize("0 * * * *");

    List<Instant> fires = CronSchedule.nextFires(cron6, lordHowe, after, 6);

    assertThat(fires.getFirst()).isAfter(after);
    for (int i = 1; i < fires.size(); i++) {
      assertThat(fires.get(i)).isAfter(fires.get(i - 1));
    }
    CronSchedule.checkMinimumInterval(cron6, lordHowe, after);
  }

  @Test
  void hourly_inLordHoweFallBackFromLaterInTheHour_stillAcceptedAndIncreasing() {
    ZoneId lordHowe = ZoneId.of("Australia/Lord_Howe");
    Instant after = Instant.parse("2026-04-04T14:29:59Z");
    String cron6 = CronSchedule.normalize("0 * * * *");

    List<Instant> fires = CronSchedule.nextFires(cron6, lordHowe, after, 6);

    assertThat(fires.getFirst()).isAfter(after);
    for (int i = 1; i < fires.size(); i++) {
      assertThat(fires.get(i)).isAfter(fires.get(i - 1));
    }
    CronSchedule.checkMinimumInterval(cron6, lordHowe, after);
  }

  @Test
  void hourly_acrossSpringForwardInEuropeBerlin_fireTimesStrictlyIncrease() {
    ZoneId berlin = ZoneId.of("Europe/Berlin");
    Instant after = Instant.parse("2026-03-28T22:00:00Z");
    String cron6 = CronSchedule.normalize("0 * * * *");

    List<Instant> fires = CronSchedule.nextFires(cron6, berlin, after, 6);

    for (int i = 1; i < fires.size(); i++) {
      assertThat(fires.get(i)).isAfter(fires.get(i - 1));
    }
    CronSchedule.checkMinimumInterval(cron6, berlin, after);
  }
}
