package dev.emitkit.api.orgs;

import static dev.emitkit.common.flags.FeatureFlag.INVITES;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberId;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.vcs.VcsOrg;
import dev.emitkit.vcs.VcsOrg.VcsRole;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.vcs.error.VcsServerException;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import dev.emitkit.vcs.ratelimit.RateLimitPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/**
 * INV-01 (task 3): admin removal of a member and the {@code willReturnOnSync} hint, which says
 * whether GitHub sync will add the member back. Runs against Postgres, Redis and RabbitMQ.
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
class INV01MemberRemovalIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String MEMBER = "/api/v1/orgs/{orgId}/members/{userId}";
  private static final String UNKNOWN_USER = "01ZZZZZZZZZZZZZZZZZZZZZZZZ";

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  @MockitoBean private VcsProvider vcsProvider;

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;

  private final InMemoryVcsClient vcs = new InMemoryVcsClient();
  private final List<String> orgIds = new ArrayList<>();
  private final List<String> userIds = new ArrayList<>();

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(INVITES, true);
    when(vcsProvider.forProject(anyString(), any(RateLimitPolicy.class))).thenReturn(vcs);
    // Invites and outbox rows reference orgs and users with no ON DELETE, so they go first.
    jdbc.sql("delete from org_invites").update();
    jdbc.sql("delete from outbox_events").update();
  }

  @AfterEach
  void cleanUp() {
    flags.resetAll();
    for (String orgId : orgIds) {
      jdbc.sql("delete from org_invites where org_id = :org").param("org", orgId).update();
      jdbc.sql("delete from outbox_events where org_id = :org").param("org", orgId).update();
      jdbc.sql("delete from org_members where org_id = :org").param("org", orgId).update();
      jdbc.sql("delete from organizations where id = :org").param("org", orgId).update();
    }
    for (String userId : userIds) {
      jdbc.sql("delete from users where id = :id").param("id", userId).update();
    }
    orgIds.clear();
    userIds.clear();
  }

  // ---- willReturnOnSync ----------------------------------------------------------------------

  @Test
  void removeSyncMember_stillInGitHubOrg_returnsWillReturnOnSyncTrue() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User target = addMember(org, EDITOR, RoleSource.SYNC);
    vcs.orgs(new VcsOrg(org.getVcsOrgId(), "acme", "Acme", false, VcsRole.MEMBER));

    remove(org, target.getId(), admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.willReturnOnSync").value(true));

    assertThat(memberExists(org, target)).isFalse();
  }

  @Test
  void removeSyncMember_notInGitHubOrg_returnsWillReturnOnSyncFalse() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User target = addMember(org, EDITOR, RoleSource.SYNC);
    vcs.orgs(new VcsOrg("gh-some-other-org", "other", "Other", false, VcsRole.MEMBER));

    remove(org, target.getId(), admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.willReturnOnSync").value(false));

    assertThat(memberExists(org, target)).isFalse();
  }

  @ParameterizedTest
  @MethodSource("lookupFailures")
  void removeSyncMember_gitHubLookupFails_returnsWillReturnOnSyncTrue(RuntimeException failure)
      throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User target = addMember(org, EDITOR, RoleSource.SYNC);
    vcs.failNext("listOrgs", failure);

    remove(org, target.getId(), admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.willReturnOnSync").value(true));

    assertThat(memberExists(org, target)).isFalse();
  }

  static Stream<RuntimeException> lookupFailures() {
    return Stream.of(
        new VcsServerException("github is unavailable"),
        new VcsAuthException("token was revoked"),
        new IllegalStateException("unexpected failure"));
  }

  @Test
  void removeManualMember_notInGitHubOrg_returnsWillReturnOnSyncFalse() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User target = addMember(org, VIEWER, RoleSource.MANUAL);
    // Sync re-adds any user still in the GitHub org, so a manual member gone from it stays gone.
    vcs.orgs(new VcsOrg("gh-some-other-org", "other", "Other", false, VcsRole.MEMBER));

    remove(org, target.getId(), admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.willReturnOnSync").value(false));

    assertThat(memberExists(org, target)).isFalse();
    assertThat(vcs.calls("listOrgs")).isNotEmpty();
  }

  @Test
  void removeManualMember_stillInGitHubOrg_returnsWillReturnOnSyncTrue() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User target = addMember(org, VIEWER, RoleSource.MANUAL);
    // Sync re-adds any user still in the GitHub org, whatever their old role source was.
    vcs.orgs(new VcsOrg(org.getVcsOrgId(), "acme", "Acme", false, VcsRole.MEMBER));

    remove(org, target.getId(), admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.willReturnOnSync").value(true));

    assertThat(memberExists(org, target)).isFalse();
    assertThat(vcs.calls("listOrgs")).isNotEmpty();
  }

  // ---- last admin, flag, roles, not found ----------------------------------------------------

  @Test
  void removeLastAdmin_returns400_validationFailed() throws Exception {
    Organization org = newOrg();
    User onlyAdmin = addMember(org, ADMIN, RoleSource.SYNC);
    addMember(org, EDITOR, RoleSource.SYNC);

    remove(org, onlyAdmin.getId(), onlyAdmin)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value("An organization needs at least one admin"));

    assertThat(memberExists(org, onlyAdmin)).isTrue();
    assertThat(auditCount(org)).isZero();
  }

  @Test
  void removeAdmin_whenAnotherAdminExists_succeeds() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User otherAdmin = addMember(org, ADMIN, RoleSource.SYNC);

    remove(org, otherAdmin.getId(), admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.willReturnOnSync").value(false));

    assertThat(memberExists(org, otherAdmin)).isFalse();
    assertThat(memberExists(org, admin)).isTrue();
  }

  @Test
  void removeSelf_whenAnotherAdminExists_succeeds() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    addMember(org, ADMIN, RoleSource.SYNC);

    remove(org, admin.getId(), admin).andExpect(status().isOk());

    assertThat(memberExists(org, admin)).isFalse();
  }

  @Test
  void removeMember_flagOff_404_v1PatchStillWorks() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User target = addMember(org, EDITOR, RoleSource.SYNC);
    flags.set(INVITES, false);

    remove(org, target.getId(), admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("organization not found"));
    assertThat(memberExists(org, target)).isTrue();

    mvc.perform(
            patch(MEMBER, org.getId(), target.getId())
                .with(csrf())
                .with(signedInAs(admin))
                .contentType(APPLICATION_JSON)
                .content("{\"role\":\"VIEWER\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.role").value("VIEWER"))
        .andExpect(jsonPath("$.roleSource").value("MANUAL"));
  }

  @Test
  void removeMember_requiresAdmin_returns403() throws Exception {
    Organization org = newOrg();
    User editor = addMember(org, EDITOR, RoleSource.SYNC);
    User viewer = addMember(org, VIEWER, RoleSource.SYNC);

    remove(org, viewer.getId(), editor)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    assertThat(memberExists(org, viewer)).isTrue();
  }

  @Test
  void removeNonMember_returns404() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User target = addMember(org, EDITOR, RoleSource.SYNC);
    User outsider = user();

    remove(org, target.getId(), outsider)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("organization not found"));
    assertThat(memberExists(org, target)).isTrue();

    remove(org, UNKNOWN_USER, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("member not found"));
  }

  // ---- audit ---------------------------------------------------------------------------------

  @Test
  void removeMember_writesMemberRemoveAudit() throws Exception {
    Organization org = newOrg();
    User admin = addMember(org, ADMIN, RoleSource.SYNC);
    User target = addMember(org, EDITOR, RoleSource.MANUAL);

    remove(org, target.getId(), admin).andExpect(status().isOk());

    List<Map<String, Object>> rows =
        jdbc.sql(
                "select actor_type, actor_id, target_type, target_id,"
                    + " metadata::text as metadata from audit_events"
                    + " where org_id = :org and action = 'member.remove'")
            .param("org", org.getId())
            .query()
            .listOfRows();
    assertThat(rows).hasSize(1);
    Map<String, Object> row = rows.get(0);
    assertThat(row)
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", admin.getId())
        .containsEntry("target_type", "member")
        .containsEntry("target_id", target.getId());
    assertThat(JSON.readTree((String) row.get("metadata")))
        .isEqualTo(JSON.readTree("{\"roleSource\":\"MANUAL\"}"));
  }

  // ---- helpers -------------------------------------------------------------------------------

  private Organization newOrg() {
    String slug = "inv01" + lower(Ids.newUlid());
    Organization org =
        organizations.save(new Organization(null, "github", "gh-" + slug, slug, slug, false, null));
    orgIds.add(org.getId());
    return org;
  }

  /** Creates a user with a membership of the given role and source, and returns the user. */
  private User addMember(Organization org, Role role, RoleSource source) {
    User user = user();
    orgMembers.save(new OrgMember(org.getId(), user.getId(), role, source));
    return user;
  }

  private User user() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    String login = "u" + lower(Ids.newUlid());
    User user =
        users.save(
            new User(
                null, githubId, login, null, null, "https://avatars.example.com/u/" + githubId));
    userIds.add(user.getId());
    return user;
  }

  private ResultActions remove(Organization org, String userId, User actor) throws Exception {
    return mvc.perform(delete(MEMBER, org.getId(), userId).with(csrf()).with(signedInAs(actor)));
  }

  private boolean memberExists(Organization org, User user) {
    return orgMembers.existsById(new OrgMemberId(org.getId(), user.getId()));
  }

  private int auditCount(Organization org) {
    return jdbc.sql(
            "select count(*) from audit_events where org_id = :org and action = 'member.remove'")
        .param("org", org.getId())
        .query(Integer.class)
        .single();
  }

  private static String lower(String value) {
    return value.toLowerCase(Locale.ROOT);
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
