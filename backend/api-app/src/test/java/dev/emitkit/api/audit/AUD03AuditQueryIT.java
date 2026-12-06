package dev.emitkit.api.audit;

import static dev.emitkit.common.flags.FeatureFlag.AUDIT_LOG;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.domain.AuditActorType;
import dev.emitkit.domain.AuditEvent;
import dev.emitkit.domain.AuditEventRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcProperties;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AUD-03 task 1: {@code GET /api/v1/orgs/{orgId}/audit} returns one org's audit rows, newest first,
 * one keyset page at a time. Each test uses fresh organizations, so it reads only its own rows.
 * Audit rows cannot be deleted, so the tests never clean up.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class AUD03AuditQueryIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String LIST = "/api/v1/orgs/{orgId}/audit";
  private static final String CSV_HEADER =
      "id,created_at,actor_type,actor_id,action,target_type,target_id,metadata,ip,user_agent";
  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private MockMvc mvc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private AuditEventRepository events;
  @Autowired private WebMvcProperties webMvc;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(AUDIT_LOG, true);
  }

  @Test
  void listAsAdmin_newestFirst_withEveryField() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    AuditEvent older =
        record(org, "alice", "run.trigger", "run", "RUN-1", "203.0.113.7", "agent/1", T0);
    AuditEvent newer =
        record(org, "bob", "project.create", null, null, null, null, T0.plusSeconds(60));

    JsonNode body = json(list(org, admin));

    assertThat(ids(body)).containsExactly(newer.getId(), older.getId());
    assertThat(body.get("nextCursor").isNull()).isTrue();
    JsonNode first = body.get("items").get(0);
    assertThat(first.get("createdAt").asString()).isEqualTo(newer.getCreatedAt().toString());
    assertThat(first.get("actorType").asString()).isEqualTo("USER");
    assertThat(first.get("actorId").asString()).isEqualTo("bob");
    assertThat(first.get("action").asString()).isEqualTo("project.create");
    assertThat(first.get("metadata").get("n").asInt()).isEqualTo(1);
    assertThat(first.get("targetType").isNull()).isTrue();
    assertThat(first.get("targetId").isNull()).isTrue();
    assertThat(first.get("ip").isNull()).isTrue();
    assertThat(first.get("userAgent").isNull()).isTrue();
    JsonNode second = body.get("items").get(1);
    assertThat(second.get("ip").asString()).isEqualTo("203.0.113.7");
    assertThat(second.get("userAgent").asString()).isEqualTo("agent/1");
    assertThat(second.get("targetId").asString()).isEqualTo("RUN-1");
  }

  @Test
  void keysetPagination_fiveRowsLimitTwo_pagesAreContiguous() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    List<String> oldestFirst = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      oldestFirst.add(record(org, "alice", "run.trigger", null, null, T0.plusSeconds(i)).getId());
    }
    List<String> newestFirst = oldestFirst.reversed();

    JsonNode page1 = json(list(org, admin, "limit", "2"));
    assertThat(ids(page1)).containsExactly(newestFirst.get(0), newestFirst.get(1));
    String cursor1 = page1.get("nextCursor").asString();

    JsonNode page2 = json(list(org, admin, "limit", "2", "cursor", cursor1));
    assertThat(ids(page2)).containsExactly(newestFirst.get(2), newestFirst.get(3));
    String cursor2 = page2.get("nextCursor").asString();

    JsonNode page3 = json(list(org, admin, "limit", "2", "cursor", cursor2));
    assertThat(ids(page3)).containsExactly(newestFirst.get(4));
    assertThat(page3.get("nextCursor").isNull()).isTrue();
  }

  @Test
  void filterByActorActionTargetType_andTargetId_exactMatch() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    AuditEvent a = record(org, "alice", "run.trigger", "run", "RUN-1", T0);
    AuditEvent b = record(org, "alice2", "run.trigger", "run", "RUN-10", T0.plusSeconds(1));
    AuditEvent c = record(org, "alice", "run.cancel", "project", "RUN-1", T0.plusSeconds(2));

    assertThat(ids(json(list(org, admin, "actor", "alice")))).containsExactly(c.getId(), a.getId());
    assertThat(ids(json(list(org, admin, "action", "run.trigger"))))
        .containsExactly(b.getId(), a.getId());
    assertThat(ids(json(list(org, admin, "targetType", "run"))))
        .containsExactly(b.getId(), a.getId());
    assertThat(ids(json(list(org, admin, "targetId", "RUN-1"))))
        .containsExactly(c.getId(), a.getId());
    assertThat(ids(json(list(org, admin, "actor", "alice", "action", "run.trigger"))))
        .containsExactly(a.getId());
  }

  @Test
  void fromInclusive_toExclusive() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    record(org, "alice", "a", null, null, T0);
    AuditEvent atFrom = record(org, "alice", "b", null, null, T0.plusSeconds(60));
    record(org, "alice", "c", null, null, T0.plusSeconds(120));

    JsonNode body =
        json(
            list(
                org,
                admin,
                "from",
                T0.plusSeconds(60).toString(),
                "to",
                T0.plusSeconds(120).toString()));

    assertThat(ids(body)).containsExactly(atFrom.getId());
  }

  @Test
  void fromAfterTo_returns400() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    list(org, admin, "from", T0.plusSeconds(60).toString(), "to", T0.toString())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void unparseableFrom_returns400() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    list(org, admin, "from", "yesterday")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void limitOutOfRange_returns400() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    list(org, admin, "limit", "0")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    list(org, admin, "limit", "201")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void malformedCursor_returns400WithMessage() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    list(org, admin, "cursor", "!!not-a-cursor!!")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value("cursor is malformed"));
  }

  @Test
  void blankFilters_treatedAsAbsent() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    AuditEvent older = record(org, "alice", "run.trigger", "run", "RUN-1", T0);
    AuditEvent newer = record(org, "bob", "project.create", null, null, T0.plusSeconds(60));

    JsonNode unfiltered = json(list(org, admin));
    JsonNode blank = json(list(org, admin, "actor", "", "action", "", "from", "", "cursor", ""));
    JsonNode whitespace =
        json(list(org, admin, "targetType", "   ", "targetId", " ", "to", "\t", "cursor", "  "));

    assertThat(ids(unfiltered)).containsExactly(newer.getId(), older.getId());
    assertThat(ids(blank)).containsExactlyElementsOf(ids(unfiltered));
    assertThat(ids(whitespace)).containsExactlyElementsOf(ids(unfiltered));
  }

  @Test
  void sameCreatedAtOnManyRows_idTieBreakKeepsPagesContiguous() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    List<String> all = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      all.add(record(org, "alice", "run.trigger", null, null, T0).getId());
    }
    List<String> expected = all.stream().sorted(Comparator.reverseOrder()).toList();

    List<String> seen = new ArrayList<>();
    String cursor = null;
    do {
      ResultActions request =
          cursor == null
              ? list(org, admin, "limit", "2")
              : list(org, admin, "limit", "2", "cursor", cursor);
      JsonNode page = json(request);
      seen.addAll(ids(page));
      cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
    } while (cursor != null);

    assertThat(seen).containsExactlyElementsOf(expected);
  }

  @Test
  void otherOrgRowsAndPlatformRows_neverReturned() throws Exception {
    Organization orgA = newOrg();
    Organization orgB = newOrg();
    User admin = newMember(orgA, ADMIN);
    AuditEvent mine = record(orgA, "alice", "run.trigger", null, null, T0);
    record(orgB, "alice", "run.trigger", null, null, T0.plusSeconds(1));
    insert(null, "alice", "run.trigger", null, null, "203.0.113.7", "agent/1", T0.plusSeconds(2));

    assertThat(ids(json(list(orgA, admin)))).containsExactly(mine.getId());
  }

  @Test
  void editorAndViewer_returns403() throws Exception {
    Organization org = newOrg();
    User editor = newMember(org, EDITOR);
    User viewer = newMember(org, VIEWER);

    list(org, editor)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    list(org, viewer)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
  }

  @Test
  void nonMember_returns404() throws Exception {
    Organization org = newOrg();
    User stranger = newUser();

    list(org, stranger)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("organization not found"));
  }

  @Test
  void flagOff_returns404_evenForAdmin() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    flags.set(AUDIT_LOG, false);

    list(org, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void flagAllowlistedForOtherOrgOnly_returns404() throws Exception {
    Organization orgA = newOrg();
    Organization orgB = newOrg();
    User adminA = newMember(orgA, ADMIN);
    User adminB = newMember(orgB, ADMIN);
    flags.allowOrgs(AUDIT_LOG, orgB.getId());

    list(orgA, adminA)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    list(orgB, adminB).andExpect(status().isOk());
  }

  @Test
  void csv_returnsEveryMatchingRowAcrossBatches() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    // Three rows share each instant, so the id tie-break crosses the 500-row batch boundary.
    List<AuditEvent> rows = new ArrayList<>();
    for (int i = 0; i < 1200; i++) {
      rows.add(
          new AuditEvent(
              null,
              org.getId(),
              AuditActorType.USER,
              "alice",
              "run.trigger",
              null,
              null,
              Map.of("n", 1),
              null,
              null,
              T0.plusSeconds(i / 3)));
    }
    List<AuditEvent> saved = events.saveAll(rows);
    List<String> expected =
        saved.stream()
            .sorted(
                Comparator.<AuditEvent, Instant>comparing(AuditEvent::getCreatedAt)
                    .thenComparing(AuditEvent::getId)
                    .reversed())
            .map(AuditEvent::getId)
            .toList();

    String[] lines =
        csvBody(org, admin).getResponse().getContentAsString(StandardCharsets.UTF_8).split("\r\n");

    assertThat(lines).hasSize(1201);
    assertThat(lines[0]).isEqualTo(CSV_HEADER);
    List<String> seen = new ArrayList<>();
    for (int i = 1; i < lines.length; i++) {
      seen.add(lines[i].substring(0, lines[i].indexOf(',')));
    }
    assertThat(seen).containsExactlyElementsOf(expected);
  }

  @Test
  void csv_headersAndContentDisposition() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    AuditEvent row =
        record(org, "bob", "project.create", null, null, null, null, T0.plusSeconds(60));

    MvcResult result = csvBody(org, admin);

    assertThat(result.getResponse().getHeader("Content-Type")).isEqualTo("text/csv; charset=utf-8");
    assertThat(result.getResponse().getHeader("Content-Disposition"))
        .isEqualTo("attachment; filename=\"audit-" + org.getId() + ".csv\"");
    String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertThat(body)
        .isEqualTo(
            CSV_HEADER
                + "\r\n"
                + row.getId()
                + ",2026-12-01T10:01:00Z,USER,bob,project.create,,,\"{\"\"n\"\":1}\",,\r\n");
  }

  @Test
  void csv_ignoresLimitAndCursor() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    for (int i = 0; i < 5; i++) {
      record(org, "alice", "run.trigger", null, null, T0.plusSeconds(i));
    }

    String body =
        csvBody(org, admin, "limit", "2", "cursor", "!!not-a-cursor!!")
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    assertThat(body.split("\\r\\n")).hasSize(6);
  }

  @Test
  void csv_appliesFilters_andOtherOrgRowsNeverIncluded() throws Exception {
    Organization orgA = newOrg();
    Organization orgB = newOrg();
    User admin = newMember(orgA, ADMIN);
    AuditEvent mine = record(orgA, "alice", "run.trigger", null, null, T0);
    record(orgA, "bob", "run.trigger", null, null, T0.plusSeconds(1));
    record(orgB, "alice", "run.trigger", null, null, T0.plusSeconds(2));
    insert(null, "alice", "run.trigger", null, null, "203.0.113.7", "agent/1", T0.plusSeconds(3));

    String body =
        csvBody(orgA, admin, "actor", "alice")
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    assertThat(body.split("\\r\\n"))
        .containsExactly(
            CSV_HEADER,
            mine.getId()
                + ",2026-12-01T10:00:00Z,USER,alice,run.trigger,,,\"{\"\"n\"\":1}\",203.0.113.7,agent/1");
  }

  @Test
  void csv_invalidFilter_returns400BeforeStreaming() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);

    csv(org, admin, "from", T0.plusSeconds(60).toString(), "to", T0.toString())
        .andExpect(request().asyncNotStarted())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void csv_forbiddenForEditor() throws Exception {
    Organization org = newOrg();
    User editor = newMember(org, EDITOR);

    csv(org, editor)
        .andExpect(request().asyncNotStarted())
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
  }

  @Test
  void csv_flagOff_returns404() throws Exception {
    Organization org = newOrg();
    User admin = newMember(org, ADMIN);
    flags.set(AUDIT_LOG, false);

    csv(org, admin)
        .andExpect(request().asyncNotStarted())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void asyncRequestTimeout_boundsStreamingExports() {
    // Tomcat's default is 30 s, which cuts off a long CSV export mid-stream.
    assertThat(webMvc.getAsync().getRequestTimeout()).isEqualTo(Duration.ofMinutes(10));
  }

  // ---- helpers ----

  private ResultActions csv(Organization org, User caller, String... nameValues) throws Exception {
    MockHttpServletRequestBuilder request =
        get(LIST, org.getId()).with(signedInAs(caller)).param("format", "csv");
    for (int i = 0; i < nameValues.length; i += 2) {
      request.param(nameValues[i], nameValues[i + 1]);
    }
    return mvc.perform(request);
  }

  /** Runs a CSV export through its async dispatch and returns the finished response. */
  private MvcResult csvBody(Organization org, User caller, String... nameValues) throws Exception {
    MvcResult started =
        csv(org, caller, nameValues).andExpect(request().asyncStarted()).andReturn();
    return mvc.perform(asyncDispatch(started)).andExpect(status().isOk()).andReturn();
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

  private AuditEvent record(
      Organization org,
      String actorId,
      String action,
      @Nullable String targetType,
      @Nullable String targetId,
      Instant createdAt) {
    return record(org, actorId, action, targetType, targetId, "203.0.113.7", "agent/1", createdAt);
  }

  private AuditEvent record(
      Organization org,
      String actorId,
      String action,
      @Nullable String targetType,
      @Nullable String targetId,
      @Nullable String ip,
      @Nullable String userAgent,
      Instant createdAt) {
    return insert(org.getId(), actorId, action, targetType, targetId, ip, userAgent, createdAt);
  }

  /** Writes a row for {@code orgId}, or a platform row when {@code orgId} is null. */
  private AuditEvent insert(
      @Nullable String orgId,
      String actorId,
      String action,
      @Nullable String targetType,
      @Nullable String targetId,
      @Nullable String ip,
      @Nullable String userAgent,
      Instant createdAt) {
    return events.save(
        new AuditEvent(
            null,
            orgId,
            AuditActorType.USER,
            actorId,
            action,
            targetType,
            targetId,
            Map.of("n", 1),
            ip,
            userAgent,
            createdAt));
  }

  private ResultActions list(Organization org, User caller, String... nameValues) throws Exception {
    return list(org.getId(), caller, nameValues);
  }

  private ResultActions list(String orgId, User caller, String... nameValues) throws Exception {
    MockHttpServletRequestBuilder request = get(LIST, orgId).with(signedInAs(caller));
    for (int i = 0; i < nameValues.length; i += 2) {
      request.param(nameValues[i], nameValues[i + 1]);
    }
    return mvc.perform(request);
  }

  private static JsonNode json(ResultActions result) throws Exception {
    return JSON.readTree(
        result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  private static List<String> ids(JsonNode page) {
    List<String> out = new ArrayList<>();
    page.get("items").forEach(item -> out.add(item.get("id").asString()));
    return out;
  }

  private static String unique() {
    return UUID.randomUUID().toString().substring(0, 12);
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
