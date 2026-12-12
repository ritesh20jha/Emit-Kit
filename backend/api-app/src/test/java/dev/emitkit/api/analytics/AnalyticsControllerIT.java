package dev.emitkit.api.analytics;

import static dev.emitkit.common.flags.FeatureFlag.ANALYTICS;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ANL-02 (task 3): {@code GET /api/v1/orgs/{orgId}/analytics}. Today is fixed at 2026-11-28 (UTC),
 * so the 27th and 28th are live and older days come from {@code run_daily_stats}. Each test uses
 * fresh organizations and clears the run tables before and after.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class AnalyticsControllerIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  /**
   * Primary, so the service reads "today" from this clock. The name differs from ScheduleConfig's.
   */
  @TestConfiguration(proxyBeanMethods = false)
  static class FixedClock {
    @Bean
    @Primary
    Clock analyticsControllerTestClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  private static final String PATH = "/api/v1/orgs/{orgId}/analytics";
  private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
  private static final LocalDate DAY_25 = LocalDate.of(2026, 11, 25);
  private static final LocalDate DAY_26 = LocalDate.of(2026, 11, 26);
  private static final LocalDate DAY_27 = LocalDate.of(2026, 11, 27);
  private static final Instant NOON_25 = Instant.parse("2026-11-25T12:00:00Z");
  private static final Instant NOON_26 = Instant.parse("2026-11-26T12:00:00Z");
  private static final Instant NOON_27 = Instant.parse("2026-11-27T12:00:00Z");
  private static final Instant NOON_28 = Instant.parse("2026-11-28T12:00:00Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private MockMvc mvc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private JdbcClient jdbc;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(ANALYTICS, true);
    clearTables();
  }

  @AfterEach
  void tearDown() {
    clearTables();
  }

  @Test
  void returnsZeroFilledDaysForTheRange() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    JsonNode body = ok(org, admin, "from", "2026-11-01", "to", "2026-11-03");

    assertThat(body.get("from").asString()).isEqualTo("2026-11-01");
    assertThat(body.get("to").asString()).isEqualTo("2026-11-03");
    assertNullField(body, "projectId");
    assertThat(dates(body)).containsExactly("2026-11-01", "2026-11-02", "2026-11-03");
    assertThat(runs(body)).containsExactly(0, 0, 0);
    JsonNode first = day(body, 0);
    assertThat(first.get("statusCounts").size()).isZero();
    assertNullField(first, "successRate");
    assertNullField(first, "p50Ms");
    assertNullField(first, "p95Ms");
    assertThat(first.get("stepP95Ms").size()).isZero();
    assertThat(first.get("breakingCount").asInt()).isZero();
    assertThat(first.get("versionsReleased").asInt()).isZero();
    assertThat(body.get("topFailureCodes").size()).isZero();
  }

  @Test
  void olderDaysComeFromRollupAndYesterdayAndTodayAreLive() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    Project p = newProject(org, admin);
    insertStat(org, p, DAY_25, "{\"SUCCESS\": 2}");
    // Raw runs on the 26th have no rollup row, so that day is read from the rollup and shows 0.
    run(p, "SUCCESS", NOON_26, null);
    run(p, "SUCCESS", NOON_27, null);
    run(p, "FAILED", NOON_28, null);

    JsonNode body = ok(org, admin, "from", "2026-11-25", "to", "2026-11-28");

    assertThat(runs(body)).containsExactly(2, 0, 1, 1);
    assertThat(day(body, 0).get("statusCounts").get("SUCCESS").asInt()).isEqualTo(2);
    assertThat(day(body, 2).get("statusCounts").get("SUCCESS").asInt()).isEqualTo(1);
    assertThat(day(body, 3).get("statusCounts").get("FAILED").asInt()).isEqualTo(1);
  }

  @Test
  void successRateExcludesDryRunsAndOtherTerminalStates() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    Project p = newProject(org, admin);
    for (int i = 0; i < 3; i++) {
      run(p, "SUCCESS", NOON_27, 10L);
    }
    run(p, "FAILED", NOON_27, 10L);
    run(p, "CANCELLED", NOON_27, 10L);
    for (int i = 0; i < 5; i++) {
      run(p, "QUEUED", NOON_27, null);
    }
    set(run(p, "SUCCESS", NOON_27, 10L), "dry_run", true);

    JsonNode day = day(ok(org, admin, "from", "2026-11-27", "to", "2026-11-27"), 0);

    assertThat(day.get("runs").asInt()).isEqualTo(10);
    assertThat(day.get("successRate").asDouble()).isEqualTo(0.6);
    assertThat(day.get("statusCounts").size()).isEqualTo(4);
    assertThat(day.get("statusCounts").get("SUCCESS").asInt()).isEqualTo(3);
    assertThat(day.get("statusCounts").get("FAILED").asInt()).isEqualTo(1);
    assertThat(day.get("statusCounts").get("CANCELLED").asInt()).isEqualTo(1);
    assertThat(day.get("statusCounts").get("QUEUED").asInt()).isEqualTo(5);
  }

  @Test
  void topFailureCodesCountedAndSorted() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    Project p = newProject(org, admin);
    for (int i = 0; i < 3; i++) {
      set(run(p, "FAILED", NOON_27, 10L), "failure_code", "CHECK_FAILED");
    }
    set(run(p, "FAILED", NOON_27, 10L), "failure_code", "GENERATOR_ERROR");
    // A dry run that failed with GENERATOR_ERROR is not counted.
    String dry = set(run(p, "FAILED", NOON_27, 10L), "failure_code", "GENERATOR_ERROR");
    set(dry, "dry_run", true);

    JsonNode body = ok(org, admin, "from", "2026-11-27", "to", "2026-11-28");

    assertThat(body.get("topFailureCodes").size()).isEqualTo(2);
    JsonNode first = body.get("topFailureCodes").get(0);
    assertThat(first.get("code").asString()).isEqualTo("CHECK_FAILED");
    assertThat(first.get("count").asInt()).isEqualTo(3);
    JsonNode second = body.get("topFailureCodes").get(1);
    assertThat(second.get("code").asString()).isEqualTo("GENERATOR_ERROR");
    assertThat(second.get("count").asInt()).isEqualTo(1);
  }

  @Test
  void orgWidePercentilesAreLiveAcrossProjects() throws Exception {
    // Over the raw runs the org p50 is 10s and p95 is 27s. Averaging per-project figures would not.
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    Project p = newProject(org, admin);
    Project q = newProject(org, admin);
    for (int i = 0; i < 3; i++) {
      run(p, "SUCCESS", NOON_27, 10L);
    }
    run(q, "SUCCESS", NOON_27, 30L);

    JsonNode day = day(ok(org, admin, "from", "2026-11-27", "to", "2026-11-27"), 0);

    assertThat(day.get("p50Ms").asLong()).isEqualTo(10_000L);
    assertThat(day.get("p95Ms").asLong()).isEqualTo(27_000L);
  }

  @Test
  void projectScope_storedDaysAsTheyAre_liveDaysOfThatProjectOnly() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    Project p = newProject(org, admin);
    Project q = newProject(org, admin);
    insertStat(
        org,
        p,
        DAY_25,
        "{\"SUCCESS\": 2, \"FAILED\": 1}",
        42_000L,
        130_000L,
        "{\"FETCH_SPEC\": 1200}",
        1,
        2);
    insertStat(org, q, DAY_25, "{\"SUCCESS\": 9}");
    run(p, "SUCCESS", NOON_27, 10L);
    run(q, "FAILED", NOON_27, 10L);

    JsonNode body =
        ok(org, admin, "projectId", p.getId(), "from", "2026-11-25", "to", "2026-11-27");

    assertThat(body.get("projectId").asString()).isEqualTo(p.getId());
    assertThat(runs(body)).containsExactly(3, 0, 1);
    JsonNode stored = day(body, 0);
    assertThat(stored.get("successRate").asDouble()).isEqualTo(2.0 / 3.0);
    assertThat(stored.get("p50Ms").asLong()).isEqualTo(42_000L);
    assertThat(stored.get("p95Ms").asLong()).isEqualTo(130_000L);
    assertThat(stored.get("stepP95Ms").get("FETCH_SPEC").asLong()).isEqualTo(1_200L);
    assertThat(stored.get("breakingCount").asInt()).isEqualTo(1);
    assertThat(stored.get("versionsReleased").asInt()).isEqualTo(2);
  }

  @Test
  void orgWide_storedDaysSumProjects_andPercentilesAreLive() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    Project p = newProject(org, admin);
    Project q = newProject(org, admin);
    insertStat(org, p, DAY_25, "{\"SUCCESS\": 2, \"FAILED\": 1}", 42_000L, 130_000L, "{}", 1, 2);
    insertStat(org, q, DAY_25, "{\"SUCCESS\": 1}", null, null, "{}", 0, 1);
    insertStat(org, p, DAY_26, "{\"SUCCESS\": 4}");
    // Raw runs on the 25th must not add to its counts; they only set the live percentiles.
    for (int i = 0; i < 3; i++) {
      run(p, "SUCCESS", NOON_25, 10L);
    }
    run(q, "SUCCESS", NOON_25, 30L);

    JsonNode body = ok(org, admin, "from", "2026-11-25", "to", "2026-11-26");

    assertThat(runs(body)).containsExactly(4, 4);
    JsonNode day25 = day(body, 0);
    assertThat(day25.get("statusCounts").get("SUCCESS").asInt()).isEqualTo(3);
    assertThat(day25.get("statusCounts").get("FAILED").asInt()).isEqualTo(1);
    assertThat(day25.get("breakingCount").asInt()).isEqualTo(1);
    assertThat(day25.get("versionsReleased").asInt()).isEqualTo(3);
    assertThat(day25.get("p50Ms").asLong()).isEqualTo(10_000L);
    assertThat(day25.get("p95Ms").asLong()).isEqualTo(27_000L);
  }

  @Test
  void otherOrgRunsNeverCounted() throws Exception {
    Organization orgA = newOrg();
    Organization orgB = newOrg();
    User adminA = newMember(orgA, ADMIN);
    Project pa = newProject(orgA, adminA);
    Project pb = newProject(orgB, newMember(orgB, ADMIN));
    insertStat(orgA, pa, DAY_25, "{\"SUCCESS\": 2}");
    insertStat(orgB, pb, DAY_25, "{\"SUCCESS\": 5}");
    run(pa, "SUCCESS", NOON_27, 10L);
    run(pb, "SUCCESS", NOON_27, 10L);
    run(pb, "FAILED", NOON_27, 10L);

    JsonNode body = ok(orgA, adminA, "from", "2026-11-25", "to", "2026-11-27");

    assertThat(runs(body)).containsExactly(2, 0, 1);
  }

  @Test
  void projectIdOutsideOrgOrDeleted_returns404() throws Exception {
    Organization orgA = newOrg();
    User adminA = newMember(orgA, ADMIN);
    Organization orgB = newOrg();
    Project other = newProject(orgB, newMember(orgB, ADMIN));
    Project deleted = newProject(orgA, adminA);
    jdbc.sql("update projects set deleted_at = :at where id = :id")
        .param("at", Timestamp.from(NOW))
        .param("id", deleted.getId())
        .update();

    for (String projectId : List.of(other.getId(), deleted.getId())) {
      analytics(orgA, adminA, "projectId", projectId, "from", "2026-11-27", "to", "2026-11-27")
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
  }

  @Test
  void rangeTooLong_returns400() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    LocalDate from = LocalDate.of(2026, 11, 1);

    analytics(org, admin, "from", from.toString(), "to", from.plusDays(366).toString())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void leapYearRange_366Days_isAccepted() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    JsonNode body = ok(org, admin, "from", "2028-01-01", "to", "2028-12-31");

    assertThat(body.get("days").size()).isEqualTo(366);
  }

  @Test
  void fromAfterTo_returns400() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    analytics(org, admin, "from", "2026-11-28", "to", "2026-11-27")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void missingOrMalformedFrom_returns400() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    analytics(org, admin, "to", "2026-11-27")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    analytics(org, admin, "from", "yesterday", "to", "2026-11-27")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void viewerAndEditorRoles_canRead() throws Exception {
    Organization org = newOrg();
    User viewer = newMember(org, VIEWER);
    User editor = newMember(org, EDITOR);

    ok(org, viewer, "from", "2026-11-27", "to", "2026-11-27");
    ok(org, editor, "from", "2026-11-27", "to", "2026-11-27");
  }

  @Test
  void nonMember_returns404() throws Exception {
    Organization org = newOrg();
    User stranger = newUser();

    analytics(org, stranger, "from", "2026-11-27", "to", "2026-11-27")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("organization not found"));
  }

  @Test
  void flagOff_returns404_andAllowlistingTheOrgTurnsItBackOn() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    flags.set(ANALYTICS, false);

    analytics(org, admin, "from", "2026-11-27", "to", "2026-11-27")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));

    flags.allowOrgs(ANALYTICS, org.getId());
    ok(org, admin, "from", "2026-11-27", "to", "2026-11-27");
  }

  // ---- helpers ----

  private ResultActions analytics(Organization org, User caller, String... nameValues)
      throws Exception {
    return analytics(org.getId(), caller, nameValues);
  }

  private ResultActions analytics(String orgId, User caller, String... nameValues)
      throws Exception {
    MockHttpServletRequestBuilder request = get(PATH, orgId).with(signedInAs(caller));
    for (int i = 0; i < nameValues.length; i += 2) {
      request.param(nameValues[i], nameValues[i + 1]);
    }
    return mvc.perform(request);
  }

  private JsonNode ok(Organization org, User caller, String... nameValues) throws Exception {
    String body =
        analytics(org, caller, nameValues)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JSON.readTree(body);
  }

  private static JsonNode day(JsonNode body, int index) {
    return body.get("days").get(index);
  }

  private static List<String> dates(JsonNode body) {
    List<String> out = new ArrayList<>();
    body.get("days").forEach(d -> out.add(d.get("day").asString()));
    return out;
  }

  private static List<Integer> runs(JsonNode body) {
    List<Integer> out = new ArrayList<>();
    body.get("days").forEach(d -> out.add(d.get("runs").asInt()));
    return out;
  }

  /** The field is present in the JSON and its value is null, not omitted. */
  private static void assertNullField(JsonNode node, String field) {
    assertThat(node.get(field)).as(field + " present").isNotNull();
    assertThat(node.get(field).isNull()).as(field + " is null").isTrue();
  }

  private Organization newOrg() {
    return organizations.save(
        new Organization(null, null, unique(), unique(), unique(), false, null));
  }

  private User newUser() {
    return users.save(
        new User(
            null,
            ThreadLocalRandom.current().nextLong(1, 1L << 40),
            unique(),
            "Test User",
            null,
            "https://avatars.example.com/u/" + unique()));
  }

  private User newMember(Organization org, Role role) {
    User user = newUser();
    orgMembers.save(new OrgMember(org.getId(), user.getId(), role, RoleSource.SYNC));
    return user;
  }

  /** A project with its config, so runs can reference it. */
  private Project newProject(Organization org, User creator) {
    Project project =
        projects.save(
            new Project(
                null,
                org.getId(),
                unique() + "/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                creator.getId()));
    jdbc.sql(
            "insert into project_configs (id, project_id, version, version_strategy, created_by,"
                + " created_at) values (:id, :project, 1, 'EMITKIT_MANAGED', :by, now())")
        .param("id", Ids.newUlid())
        .param("project", project.getId())
        .param("by", creator.getId())
        .update();
    return project;
  }

  /** A run created at {@code createdAt}; with {@code seconds} it also started and finished. */
  private String run(Project p, String status, Instant createdAt, @Nullable Long seconds) {
    String id = Ids.newUlid();
    jdbc.sql(
            "insert into generation_runs (id, project_id, config_id, trigger, status, created_at,"
                + " started_at, finished_at)"
                + " values (:id, :project, (select id from project_configs where project_id ="
                + " :project limit 1), 'MANUAL', :status, :created, :started, :finished)")
        .param("id", id)
        .param("project", p.getId())
        .param("status", status)
        .param("created", Timestamp.from(createdAt))
        .param("started", seconds == null ? null : Timestamp.from(createdAt))
        .param("finished", seconds == null ? null : Timestamp.from(createdAt.plusSeconds(seconds)))
        .update();
    return id;
  }

  /** Sets one column of a run. The column names are literals in this test class. */
  private String set(String runId, String column, Object value) {
    jdbc.sql("update generation_runs set " + column + " = :value where id = :id")
        .param("value", value)
        .param("id", runId)
        .update();
    return runId;
  }

  /** A stored rollup row, as the nightly job would write it, with no raw runs behind it. */
  private void insertStat(Organization org, Project p, LocalDate day, String statusCounts) {
    insertStat(org, p, day, statusCounts, null, null, "{}", 0, 0);
  }

  private void insertStat(
      Organization org,
      Project p,
      LocalDate day,
      String statusCounts,
      @Nullable Long p50,
      @Nullable Long p95,
      String stepP95,
      int breaking,
      int released) {
    jdbc.sql(
            "insert into run_daily_stats (org_id, project_id, day, status_counts, p50_ms, p95_ms,"
                + " step_p95, breaking_count, versions_released, computed_at)"
                + " values (:org, :project, :day, cast(:counts as jsonb), cast(:p50 as bigint),"
                + " cast(:p95 as bigint), cast(:steps as jsonb), :breaking, :released, now())")
        .param("org", org.getId())
        .param("project", p.getId())
        .param("day", day)
        .param("counts", statusCounts)
        .param("p50", p50)
        .param("p95", p95)
        .param("steps", stepP95)
        .param("breaking", breaking)
        .param("released", released)
        .update();
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }

  private static String unique() {
    return UUID.randomUUID().toString().substring(0, 12);
  }

  private void clearTables() {
    for (String table :
        List.of(
            "run_daily_stats",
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
  }
}
