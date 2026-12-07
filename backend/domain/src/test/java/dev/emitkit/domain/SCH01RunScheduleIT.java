package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.id.Ids;
import java.sql.Timestamp;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Schema and mapping tests for V18 run_schedules (SCH-01). */
class SCH01RunScheduleIT extends PostgresIT {

  private static final Instant NEXT_FIRE = Instant.parse("2026-12-08T08:00:00Z");

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private SpecSourceRepository sources;
  @Autowired private RunScheduleRepository schedules;
  @Autowired private JdbcTemplate jdbc;

  private User user;
  private String specSourceId;

  @BeforeEach
  void seed() {
    user = users.saveAndFlush(new User(null, 1L, "octocat", "Octo", "o@example.com", "https://a"));
    Organization org =
        orgs.saveAndFlush(new Organization(null, "github", "900", "acme", "acme", false, null));
    Project project =
        projects.saveAndFlush(
            new Project(
                null,
                org.getId(),
                "acme/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                user.getId()));
    // The projects trigger creates the default source, so no source row is written here.
    specSourceId = sources.findDefault(project.getId()).orElseThrow().getId();
  }

  @Test
  void oneSchedulePerSpecSource() {
    schedules.saveAndFlush(schedule(specSourceId));

    assertThatThrownBy(() -> schedules.saveAndFlush(schedule(specSourceId)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void disabledByDefault_whenColumnOmitted() {
    String id = Ids.newUlid();
    jdbc.update(
        "INSERT INTO run_schedules (id, spec_source_id, cron, timezone, next_fire_at, created_by,"
            + " skip_if_unchanged) VALUES (?, ?, '0 0 9 * * 1-5', 'Europe/Berlin', ?, ?, true)",
        id,
        specSourceId,
        Timestamp.from(NEXT_FIRE),
        user.getId());

    assertThat(schedules.findById(id)).hasValueSatisfying(s -> assertThat(s.isEnabled()).isFalse());
  }

  @Test
  void skipIfUnchangedDefaultsToTrue() {
    String id = Ids.newUlid();
    jdbc.update(
        "INSERT INTO run_schedules (id, spec_source_id, cron, timezone, next_fire_at, created_by,"
            + " enabled) VALUES (?, ?, '0 0 9 * * 1-5', 'Europe/Berlin', ?, ?, true)",
        id,
        specSourceId,
        Timestamp.from(NEXT_FIRE),
        user.getId());

    assertThat(schedules.findById(id))
        .hasValueSatisfying(s -> assertThat(s.isSkipIfUnchanged()).isTrue());
  }

  @Test
  void findBySpecSourceId_returnsTheSchedule() {
    RunSchedule saved = schedules.saveAndFlush(schedule(specSourceId));

    assertThat(schedules.findBySpecSourceId(specSourceId))
        .hasValueSatisfying(found -> {
          assertThat(found.getId()).isEqualTo(saved.getId());
          assertThat(found.getCron()).isEqualTo("0 0 9 * * 1-5");
          assertThat(found.getTimezone()).isEqualTo("Europe/Berlin");
          assertThat(found.getNextFireAt()).isEqualTo(NEXT_FIRE);
          assertThat(found.getCreatedBy()).isEqualTo(user.getId());
        });
    assertThat(schedules.findBySpecSourceId(Ids.newUlid())).isEmpty();
  }

  private RunSchedule schedule(String sourceId) {
    return new RunSchedule(
        null, sourceId, "0 0 9 * * 1-5", "Europe/Berlin", true, true, NEXT_FIRE, user.getId());
  }
}
