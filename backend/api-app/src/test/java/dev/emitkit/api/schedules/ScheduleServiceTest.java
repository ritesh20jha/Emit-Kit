package dev.emitkit.api.schedules;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunSchedule;
import dev.emitkit.domain.RunScheduleRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class ScheduleServiceTest {

  private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");

  private final RunScheduleRepository schedules = mock(RunScheduleRepository.class);
  private final SpecSourceRepository sources = mock(SpecSourceRepository.class);
  private final ProjectRepository projects = mock(ProjectRepository.class);
  private final ProjectAccess projectAccess = mock(ProjectAccess.class);
  private final FeatureFlags flags = mock(FeatureFlags.class);
  private final OrgMemberRepository orgMembers = mock(OrgMemberRepository.class);

  private final ScheduleService service =
      new ScheduleService(
          schedules,
          sources,
          projects,
          projectAccess,
          flags,
          orgMembers,
          Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void saveFailingOnUniqueOrForeignKey_mapsToConflict() {
    SpecSource source =
        new SpecSource(
            "src-1", "project-1", "API", "api", SpecSourceKind.REPO_FILE, "openapi.yaml", null);
    Project project =
        new Project(
            "project-1", "org-1", "acme/api", "openapi.yaml", "main", OutputMode.APPEND, "user-1");
    when(sources.findById("src-1")).thenReturn(Optional.of(source));
    when(projects.findById("project-1")).thenReturn(Optional.of(project));
    when(flags.isEnabled(FeatureFlag.SCHEDULES, "org-1")).thenReturn(true);
    when(schedules.findBySpecSourceId("src-1")).thenReturn(Optional.empty());
    when(schedules.saveAndFlush(any(RunSchedule.class)))
        .thenThrow(new DataIntegrityViolationException("duplicate key value"));

    assertThatThrownBy(() ->
            service.put("src-1", new ScheduleRequest("0 9 * * *", "UTC", true, null), "user-1"))
        .isInstanceOf(AppException.class)
        .extracting(e -> ((AppException) e).code())
        .isEqualTo(ErrorCode.CONFLICT);
  }
}
