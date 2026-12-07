package dev.emitkit.api.schedules;

import static dev.emitkit.common.flags.FeatureFlag.SCHEDULES;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/**
 * SCH-01 (task 3): the schedule endpoints of a spec source and the preview, behind the SCHEDULES
 * flag. Runs against Postgres, Redis and RabbitMQ, with the clock fixed at 2026-11-29T10:00Z.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({
  RedisTestConfig.class,
  PostgresTestConfig.class,
  RabbitTestConfig.class,
  FlagTestSupport.class
})
class SCH01SchedulesIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
  private static final String SCHEDULE = "/api/v1/spec-sources/{sid}/schedule";
  private static final String PREVIEW = "/api/v1/schedules/preview";
  private static final String UNKNOWN_SOURCE = "01ZZZZZZZZZZZZZZZZZZZZZZZZ";
  private static final String DAILY_NINE_UTC =
      "{\"cron\":\"0 9 * * *\",\"timezone\":\"UTC\",\"enabled\":true}";

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  /** Primary, so the service uses the fixed clock. The name differs from ScheduleConfig's bean. */
  @TestConfiguration(proxyBeanMethods = false)
  static class FixedClock {
    @Bean
    @Primary
    Clock scheduleTestClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private SpecSourceRepository sources;

  private User admin;
  private User colleague;
  private User editor;
  private User viewer;
  private Organization acme;
  private Project project;
  private String defaultSourceId;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(SCHEDULES, true);
    for (String table :
        List.of(
            "run_schedules",
            "generation_run_steps",
            "run_approvals",
            "run_artifacts",
            "lint_results",
            "generation_run_logs",
            "sdk_versions",
            "generation_runs",
            "spec_snapshots",
            "project_configs",
            "projects",
            "org_members",
            "organizations",
            "oauth_accounts",
            "users")) {
      jdbc.sql("delete from " + table).update();
    }

    admin = users.save(new User(null, 2L, "admin", null, null, "https://avatars.example.com/2"));
    editor = users.save(new User(null, 5L, "editor", null, null, "https://avatars.example.com/5"));
    colleague =
        users.save(new User(null, 3L, "colleague", null, null, "https://avatars.example.com/3"));
    viewer = users.save(new User(null, 4L, "viewer", null, null, "https://avatars.example.com/4"));
    acme =
        organizations.save(new Organization(null, null, "vcs-acme", "acme", "acme", false, null));
    orgMembers.save(new OrgMember(acme.getId(), admin.getId(), ADMIN, RoleSource.SYNC));
    orgMembers.save(new OrgMember(acme.getId(), colleague.getId(), ADMIN, RoleSource.SYNC));
    orgMembers.save(new OrgMember(acme.getId(), editor.getId(), EDITOR, RoleSource.SYNC));
    orgMembers.save(new OrgMember(acme.getId(), viewer.getId(), VIEWER, RoleSource.SYNC));
    project = newProject(acme.getId(), "acme/api");
    defaultSourceId = sources.findDefault(project.getId()).orElseThrow().getId();
  }

  @Test
  void putSchedule_createsRow_withNextFireAtFromClock() throws Exception {
    putSchedule(defaultSourceId, DAILY_NINE_UTC, admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.specSourceId").value(defaultSourceId))
        .andExpect(jsonPath("$.cron").value("0 0 9 * * *"))
        .andExpect(jsonPath("$.timezone").value("UTC"))
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.skipIfUnchanged").value(true))
        .andExpect(jsonPath("$.lastFiredAt").value(nullValue()))
        .andExpect(jsonPath("$.nextFireAt").value("2026-11-30T09:00:00Z"))
        .andExpect(jsonPath("$.createdBy").value(admin.getId()));
    assertThat(schedulesOf(defaultSourceId)).isEqualTo(1);
  }

  @Test
  void secondPut_updatesSameRow() throws Exception {
    putSchedule(defaultSourceId, DAILY_NINE_UTC, admin).andExpect(status().isOk());

    putSchedule(
            defaultSourceId,
            "{\"cron\":\"0 10 * * *\",\"timezone\":\"UTC\",\"enabled\":false,"
                + "\"skipIfUnchanged\":false}",
            colleague)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.cron").value("0 0 10 * * *"))
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.skipIfUnchanged").value(false))
        .andExpect(jsonPath("$.createdBy").value(admin.getId()));
    assertThat(schedulesOf(defaultSourceId)).isEqualTo(1);
    assertThat(skipIfUnchangedOf(defaultSourceId)).isFalse();
  }

  @Test
  void putHourlyPreset_disabled_stillComputesNextFireAt() throws Exception {
    putSchedule(
            defaultSourceId,
            "{\"cron\":\"0 * * * *\",\"timezone\":\"UTC\",\"enabled\":false}",
            admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.nextFireAt").value("2026-11-29T11:00:00Z"));
  }

  @Test
  void putEveryFiveMinutes_returns400() throws Exception {
    putSchedule(
            defaultSourceId,
            "{\"cron\":\"*/5 * * * *\",\"timezone\":\"UTC\",\"enabled\":true}",
            admin)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value("a schedule runs at most once an hour"));
    assertThat(schedulesOf(defaultSourceId)).isZero();
  }

  @Test
  void putMissingOrBlankFields_returns400() throws Exception {
    List<String> bodies =
        List.of(
            "{\"timezone\":\"UTC\",\"enabled\":true}",
            "{\"cron\":\"  \",\"timezone\":\"UTC\",\"enabled\":true}",
            "{\"cron\":\"0 9 * * *\",\"enabled\":true}",
            "{\"cron\":\"0 9 * * *\",\"timezone\":\"\",\"enabled\":true}",
            "{\"cron\":\"0 9 * * *\",\"timezone\":\"UTC\"}");
    for (String body : bodies) {
      putSchedule(defaultSourceId, body, admin)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(schedulesOf(defaultSourceId)).isZero();
  }

  @Test
  void getWithoutSchedule_returns404() throws Exception {
    getSchedule(defaultSourceId, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("schedule not found"));
  }

  @Test
  void deleteWithoutSchedule_returns404() throws Exception {
    deleteSchedule(defaultSourceId, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("schedule not found"));
  }

  @Test
  void deleteSchedule_returns204_thenGetReturns404() throws Exception {
    putSchedule(defaultSourceId, DAILY_NINE_UTC, admin).andExpect(status().isOk());

    deleteSchedule(defaultSourceId, admin).andExpect(status().isNoContent());

    getSchedule(defaultSourceId, admin).andExpect(status().isNotFound());
    assertThat(schedulesOf(defaultSourceId)).isZero();
  }

  @Test
  void schedulesFlagOff_returns404() throws Exception {
    putSchedule(defaultSourceId, DAILY_NINE_UTC, admin).andExpect(status().isOk());
    flags.set(SCHEDULES, false);

    getSchedule(defaultSourceId, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    putSchedule(defaultSourceId, DAILY_NINE_UTC, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    putSchedule(defaultSourceId, "{\"cron\":\"\",\"timezone\":\"UTC\",\"enabled\":true}", admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    deleteSchedule(defaultSourceId, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    getPreview(admin, "0 9 * * *", "UTC")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("Not found."));
    assertThat(schedulesOf(defaultSourceId)).isOne();
  }

  @Test
  void schedulesFlagOff_viewerGetsNotFoundNotForbidden() throws Exception {
    flags.set(SCHEDULES, false);

    getSchedule(defaultSourceId, viewer)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("spec source not found"));
  }

  @Test
  void schedulesFlagAllowlistedForOrg_returns200() throws Exception {
    flags.allowOrgs(SCHEDULES, acme.getId());

    putSchedule(
            defaultSourceId,
            "{\"cron\":\"0 9 * * *\",\"timezone\":\"UTC\",\"enabled\":false}",
            admin)
        .andExpect(status().isOk());
    getPreview(admin, "0 9 * * *", "UTC").andExpect(status().isOk());
  }

  @Test
  void deleteSpecSource_cascadesSchedule() throws Exception {
    SpecSource billing =
        sources.save(
            new SpecSource(
                null,
                project.getId(),
                "Billing API",
                "billing",
                SpecSourceKind.REPO_FILE,
                "specs/billing.yaml",
                null));
    putSchedule(billing.getId(), DAILY_NINE_UTC, admin).andExpect(status().isOk());

    jdbc.sql("delete from spec_sources where id = :id").param("id", billing.getId()).update();

    assertThat(schedulesOf(billing.getId())).isZero();
  }

  @Test
  void unknownSource_returns404() throws Exception {
    getSchedule(UNKNOWN_SOURCE, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    putSchedule(UNKNOWN_SOURCE, DAILY_NINE_UTC, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    deleteSchedule(UNKNOWN_SOURCE, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("spec source not found"));
  }

  @Test
  void sourceOfOtherOrg_returns404() throws Exception {
    Organization other =
        organizations.save(
            new Organization(null, null, "vcs-other", "other", "other", false, null));
    String otherSourceId =
        sources.findDefault(newProject(other.getId(), "other/api").getId()).orElseThrow().getId();

    putSchedule(otherSourceId, DAILY_NINE_UTC, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    assertThat(schedulesOf(otherSourceId)).isZero();
  }

  @Test
  void viewerRole_returns403() throws Exception {
    // CONFIG_EDIT is granted to ADMIN only (RolePermissions), so an EDITOR is refused as well.
    putSchedule(defaultSourceId, DAILY_NINE_UTC, viewer)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    putSchedule(defaultSourceId, DAILY_NINE_UTC, editor)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    assertThat(schedulesOf(defaultSourceId)).isZero();
  }

  @Test
  void preview_returnsFiveFireTimes() throws Exception {
    getPreview(admin, "0 9 * * *", "UTC")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fireTimes.length()").value(5))
        .andExpect(jsonPath("$.fireTimes[0]").value("2026-11-30T09:00:00Z"))
        .andExpect(jsonPath("$.fireTimes[4]").value("2026-12-04T09:00:00Z"));
  }

  @Test
  void preview_badZoneOrBlankZone_returns400() throws Exception {
    for (String zone : List.of("Mars/Olympus", "")) {
      getPreview(admin, "0 9 * * *", zone)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
  }

  @Test
  void preview_everyFiveMinutes_returns400() throws Exception {
    getPreview(admin, "*/5 * * * *", "UTC")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  private int schedulesOf(String sourceId) {
    return jdbc.sql("select count(*) from run_schedules where spec_source_id = :sid")
        .param("sid", sourceId)
        .query(Integer.class)
        .single();
  }

  private Project newProject(String orgId, String repo) {
    return projects.save(
        new Project(null, orgId, repo, "openapi.yaml", "main", OutputMode.APPEND, admin.getId()));
  }

  private boolean skipIfUnchangedOf(String sourceId) {
    return jdbc.sql("select skip_if_unchanged from run_schedules where spec_source_id = :sid")
        .param("sid", sourceId)
        .query(Boolean.class)
        .single();
  }

  private ResultActions putSchedule(String sourceId, String body, User user) throws Exception {
    return mvc.perform(
        put(SCHEDULE, sourceId)
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions getSchedule(String sourceId, User user) throws Exception {
    return mvc.perform(get(SCHEDULE, sourceId).with(signedInAs(user)));
  }

  private ResultActions deleteSchedule(String sourceId, User user) throws Exception {
    return mvc.perform(delete(SCHEDULE, sourceId).with(csrf()).with(signedInAs(user)));
  }

  private ResultActions getPreview(User user, String cron, String timezone) throws Exception {
    return mvc.perform(
        get(PREVIEW).param("cron", cron).param("timezone", timezone).with(signedInAs(user)));
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
