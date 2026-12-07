package dev.emitkit.api.schedules;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunSchedule;
import dev.emitkit.domain.RunScheduleRepository;
import dev.emitkit.domain.SpecSourceRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A spec source's cron schedule, and the preview of a cron expression. The endpoints are behind
 * {@code SCHEDULES}. The flag is checked here, for the source's organization, because the source id
 * is in the path and no organization is.
 */
@Service
public class ScheduleService {

  private static final String SOURCE_NOT_FOUND = "spec source not found";
  private static final String SCHEDULE_NOT_FOUND = "schedule not found";
  private static final String PREVIEW_NOT_FOUND = "Not found.";
  private static final int PREVIEW_COUNT = 5;

  private final RunScheduleRepository schedules;
  private final SpecSourceRepository sources;
  private final ProjectRepository projects;
  private final ProjectAccess projectAccess;
  private final FeatureFlags flags;
  private final OrgMemberRepository orgMembers;
  private final Clock clock;

  public ScheduleService(
      RunScheduleRepository schedules,
      SpecSourceRepository sources,
      ProjectRepository projects,
      ProjectAccess projectAccess,
      FeatureFlags flags,
      OrgMemberRepository orgMembers,
      Clock clock) {
    this.schedules = schedules;
    this.sources = sources;
    this.projects = projects;
    this.projectAccess = projectAccess;
    this.flags = flags;
    this.orgMembers = orgMembers;
    this.clock = clock;
  }

  /**
   * Creates or replaces the schedule of a source. The first fire time after now is computed on
   * every write, whether the schedule is enabled or not. The creator is kept on a replace.
   *
   * @throws AppException NOT_FOUND ("spec source not found") for a missing, foreign or flagged-off
   *     source; FORBIDDEN without {@code CONFIG_EDIT}; VALIDATION_FAILED for a bad cron, zone, or
   *     an expression that fires more than once an hour; CONFLICT when a concurrent request saved
   *     the schedule first or the source was removed during the save
   */
  @Transactional
  public ScheduleResponse put(String sourceId, ScheduleRequest request, String userId) {
    requireSource(sourceId);
    String cron = CronSchedule.normalize(request.cron());
    ZoneId zone = CronSchedule.zone(request.timezone());
    Instant now = clock.instant();
    CronSchedule.checkMinimumInterval(cron, zone, now);
    Instant nextFireAt = CronSchedule.nextFires(cron, zone, now, 1).getFirst();
    String timezone = zone.getId();
    boolean skipIfUnchanged = Objects.requireNonNullElse(request.skipIfUnchanged(), true);

    RunSchedule schedule =
        schedules
            .findBySpecSourceId(sourceId)
            .orElseGet(() ->
                new RunSchedule(
                    null,
                    sourceId,
                    cron,
                    timezone,
                    request.enabled(),
                    skipIfUnchanged,
                    nextFireAt,
                    userId));
    schedule.setCron(cron);
    schedule.setTimezone(timezone);
    schedule.setEnabled(request.enabled());
    schedule.setSkipIfUnchanged(skipIfUnchanged);
    schedule.setNextFireAt(nextFireAt);
    try {
      // Flushing here, inside the transaction, makes a failed insert surface as a conflict. Two
      // first PUTs can both insert (UNIQUE spec_source_id), and a source deleted after the check
      // breaks the foreign key; either would otherwise reach the client as a 500.
      return toResponse(schedules.saveAndFlush(schedule));
    } catch (DataIntegrityViolationException e) {
      throw new AppException(
          ErrorCode.CONFLICT,
          "the schedule was saved by another request; reload and try again",
          Map.of(),
          e);
    }
  }

  /**
   * The schedule of a source.
   *
   * @throws AppException NOT_FOUND ("spec source not found") for a missing, foreign or flagged-off
   *     source, or ("schedule not found") when the source has no schedule; FORBIDDEN without {@code
   *     CONFIG_EDIT}
   */
  public ScheduleResponse get(String sourceId) {
    requireSource(sourceId);
    return schedules
        .findBySpecSourceId(sourceId)
        .map(ScheduleService::toResponse)
        .orElseThrow(ScheduleService::scheduleNotFound);
  }

  /**
   * Removes the schedule of a source.
   *
   * @throws AppException as {@link #get}
   */
  @Transactional
  public void delete(String sourceId) {
    requireSource(sourceId);
    RunSchedule schedule =
        schedules.findBySpecSourceId(sourceId).orElseThrow(ScheduleService::scheduleNotFound);
    schedules.delete(schedule);
  }

  /**
   * The next five fire times of a cron expression after now. Any signed-in user may preview, when
   * {@code SCHEDULES} is on globally or for one of the user's organizations.
   *
   * @throws AppException NOT_FOUND ("Not found.") when the flag is off for the user;
   *     VALIDATION_FAILED as for {@link #put}
   */
  public SchedulePreviewResponse preview(String cron, String timezone, String userId) {
    if (!schedulesOnFor(userId)) {
      throw new AppException(ErrorCode.NOT_FOUND, PREVIEW_NOT_FOUND);
    }
    String cron6 = CronSchedule.normalize(cron);
    ZoneId zone = CronSchedule.zone(timezone);
    Instant now = clock.instant();
    CronSchedule.checkMinimumInterval(cron6, zone, now);
    return new SchedulePreviewResponse(CronSchedule.nextFires(cron6, zone, now, PREVIEW_COUNT));
  }

  /**
   * Loads a source and checks the flag for its organization, then the caller's {@code CONFIG_EDIT}.
   * A missing source or project, a flag that is off, and a non-member all answer NOT_FOUND "spec
   * source not found", so a foreign or flagged-off id does not leak. FORBIDDEN passes through.
   */
  private void requireSource(String sourceId) {
    var source = sources.findById(sourceId).orElseThrow(ScheduleService::sourceNotFound);
    Project project =
        projects.findById(source.getProjectId()).orElseThrow(ScheduleService::sourceNotFound);
    if (!flags.isEnabled(FeatureFlag.SCHEDULES, project.getOrgId())) {
      throw sourceNotFound();
    }
    try {
      projectAccess.require(project.getId(), Permission.CONFIG_EDIT);
    } catch (AppException e) {
      if (e.code() == ErrorCode.NOT_FOUND) {
        throw sourceNotFound();
      }
      throw e;
    }
  }

  private boolean schedulesOnFor(String userId) {
    return flags.isEnabled(FeatureFlag.SCHEDULES, null)
        || orgMembers.findByUserId(userId).stream()
            .anyMatch(member -> flags.isEnabled(FeatureFlag.SCHEDULES, member.getOrgId()));
  }

  private static ScheduleResponse toResponse(RunSchedule schedule) {
    return new ScheduleResponse(
        schedule.getId(),
        schedule.getSpecSourceId(),
        schedule.getCron(),
        schedule.getTimezone(),
        schedule.isEnabled(),
        schedule.isSkipIfUnchanged(),
        schedule.getLastFiredAt(),
        schedule.getNextFireAt(),
        schedule.getCreatedBy());
  }

  private static AppException sourceNotFound() {
    return new AppException(ErrorCode.NOT_FOUND, SOURCE_NOT_FOUND);
  }

  private static AppException scheduleNotFound() {
    return new AppException(ErrorCode.NOT_FOUND, SCHEDULE_NOT_FOUND);
  }
}
