package dev.emitkit.api.invites;

import static dev.emitkit.common.flags.FeatureFlag.INVITES;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberId;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/**
 * INV-01 (task 2): invite create, list, resend, cancel and accept, behind the INVITES flag. Runs
 * against Postgres, Redis and RabbitMQ.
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
class INV01InvitesIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String CREATE = "/api/v1/orgs/{orgId}/invites";
  private static final String RESEND = "/api/v1/invites/{iid}/resend";
  private static final String CANCEL = "/api/v1/invites/{iid}";
  private static final String ACCEPT = "/api/v1/invites/{token}/accept";
  private static final String UNKNOWN_INVITE = "01ZZZZZZZZZZZZZZZZZZZZZZZZ";
  private static final String UNKNOWN_TOKEN = "no-such-token";

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private SecretCipher cipher;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;

  private final List<String> orgIds = new ArrayList<>();
  private final List<String> userIds = new ArrayList<>();

  /** An org with an admin, an editor and a viewer, plus an outsider who is not a member. */
  private record Fixture(Organization org, User admin, User editor, User viewer, User outsider) {}

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(INVITES, true);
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

  // ---- create ------------------------------------------------------------------------------

  @Test
  void create_storesHashAndEncryptedToken_notPlaintext() throws Exception {
    Fixture f = newOrg();

    String iid = createPending(f, "new.person@example.dev", "EDITOR");

    String rawToken = rawToken(iid);
    Map<String, Object> row =
        jdbc.sql("select * from org_invites where id = :id").param("id", iid).query().singleRow();
    assertThat(row.get("token_hash")).isEqualTo(sha256Hex(rawToken));
    assertThat(row.get("token_enc")).isNotEqualTo(rawToken);
    assertThat(row.values()).noneMatch(value -> rawToken.equals(String.valueOf(value)));
  }

  @Test
  void create_response_hasNoToken_andFields() throws Exception {
    Fixture f = newOrg();

    createInvite(f, f.admin(), "new.person@example.dev", "EDITOR")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").isString())
        .andExpect(jsonPath("$.email").value("new.person@example.dev"))
        .andExpect(jsonPath("$.role").value("EDITOR"))
        .andExpect(jsonPath("$.invitedByLogin").value(f.admin().getLogin()))
        .andExpect(jsonPath("$.expired").value(false))
        .andExpect(jsonPath("$.token").doesNotExist())
        .andExpect(jsonPath("$.tokenHash").doesNotExist())
        .andExpect(jsonPath("$.tokenEnc").doesNotExist());
  }

  @Test
  void create_publishesInviteCreatedInSameTransaction() throws Exception {
    Fixture f = newOrg();

    String iid = createPending(f, "new.person@example.dev", "VIEWER");

    List<Map<String, Object>> outbox =
        jdbc.sql("select type, payload::text as payload from outbox_events where org_id = :org")
            .param("org", f.org().getId())
            .query()
            .listOfRows();
    assertThat(outbox).hasSize(1);
    assertThat(outbox.get(0)).containsEntry("type", "InviteCreated");
    String payload = (String) outbox.get(0).get("payload");
    Map<String, Object> data = JsonPath.read(payload, "$.data");
    assertThat(data.keySet())
        .containsExactlyInAnyOrder("inviteId", "email", "role", "invitedByUserId", "expiresAt");
    assertThat(data)
        .containsEntry("inviteId", iid)
        .containsEntry("email", "new.person@example.dev")
        .containsEntry("role", "VIEWER")
        .containsEntry("invitedByUserId", f.admin().getId());
    assertThat(payload).doesNotContain(rawToken(iid)).doesNotContain(tokenEnc(iid));
  }

  @Test
  void create_expiresIn7Days() throws Exception {
    Fixture f = newOrg();

    String body =
        createInvite(f, f.admin(), "new.person@example.dev", "EDITOR")
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Instant createdAt = Instant.parse(JsonPath.read(body, "$.createdAt"));
    Instant expiresAt = Instant.parse(JsonPath.read(body, "$.expiresAt"));
    assertThat(Duration.between(createdAt, expiresAt)).isEqualTo(Duration.ofDays(7));
  }

  @Test
  void create_email_isLowercased() throws Exception {
    Fixture f = newOrg();

    createInvite(f, f.admin(), "New.Person@Example.DEV", "EDITOR")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.email").value("new.person@example.dev"));
    assertThat(
            jdbc.sql("select email from org_invites where org_id = :org")
                .param("org", f.org().getId())
                .query(String.class)
                .single())
        .isEqualTo("new.person@example.dev");
  }

  @Test
  void create_invalidEmailOrRole_returns400() throws Exception {
    Fixture f = newOrg();
    List<String> bodies =
        List.of(
            "{\"email\":\"not-an-email\",\"role\":\"EDITOR\"}",
            "{\"email\":\"\",\"role\":\"EDITOR\"}",
            "{\"email\":\"a@example.dev\",\"role\":\"OWNER\"}",
            "{\"email\":\"a@example.dev\"}");
    for (String body : bodies) {
      mvc.perform(
              post(CREATE, f.org().getId())
                  .with(csrf())
                  .with(signedInAs(f.admin()))
                  .contentType(APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(pendingCount(f.org())).isZero();
  }

  @Test
  void create_duplicatePending_returns409() throws Exception {
    Fixture f = newOrg();
    createPending(f, "dup@example.dev", "EDITOR");

    createInvite(f, f.admin(), "DUP@example.dev", "VIEWER")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.detail").value("an invite for this email is already pending"));
    assertThat(pendingCount(f.org())).isOne();
    assertThat(outboxCount(f.org(), "InviteCreated")).isOne();
  }

  @Test
  void create_expiredPendingForSameEmail_isReplaced() throws Exception {
    Fixture f = newOrg();
    String old = createPending(f, "again@example.dev", "EDITOR");
    expire(old);

    String fresh = createPending(f, "again@example.dev", "VIEWER");

    assertThat(fresh).isNotEqualTo(old);
    assertThat(pendingCount(f.org())).isOne();
    assertThat(
            jdbc.sql("select id from org_invites where org_id = :org")
                .param("org", f.org().getId())
                .query(String.class)
                .single())
        .isEqualTo(fresh);
  }

  @Test
  void create_writesMemberInviteAudit_withoutTokenOrEmail() throws Exception {
    Fixture f = newOrg();

    String iid = createPending(f, "audited@example.dev", "EDITOR");

    List<Map<String, Object>> rows =
        jdbc.sql(
                "select actor_type, actor_id, action, target_type, target_id,"
                    + " metadata::text as metadata from audit_events"
                    + " where org_id = :org and action = 'member.invite'")
            .param("org", f.org().getId())
            .query()
            .listOfRows();
    assertThat(rows).hasSize(1);
    Map<String, Object> row = rows.get(0);
    assertThat(row)
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("target_type", "invite")
        .containsEntry("target_id", iid);
    String metadata = (String) row.get("metadata");
    assertThat(JSON.readTree(metadata)).isEqualTo(JSON.readTree("{\"role\":\"EDITOR\"}"));
    assertThat(metadata).doesNotContain("audited@example.dev").doesNotContain(rawToken(iid));
  }

  @Test
  void create_asEditorOrViewer_returns403() throws Exception {
    Fixture f = newOrg();

    createInvite(f, f.editor(), "x@example.dev", "VIEWER").andExpect(status().isForbidden());
    createInvite(f, f.viewer(), "x@example.dev", "VIEWER").andExpect(status().isForbidden());
    assertThat(pendingCount(f.org())).isZero();
    assertThat(outboxCount(f.org(), "InviteCreated")).isZero();
  }

  @Test
  void create_byNonMember_returns404() throws Exception {
    Fixture f = newOrg();

    createInvite(f, f.outsider(), "x@example.dev", "VIEWER")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("organization not found"));
  }

  // ---- list --------------------------------------------------------------------------------

  @Test
  void list_pendingOnly_newestFirst_withExpiredFlag() throws Exception {
    Fixture f = newOrg();
    String older = createPending(f, "older@example.dev", "EDITOR");
    String newer = createPending(f, "newer@example.dev", "VIEWER");
    String accepted = createPending(f, "accepted@example.dev", "VIEWER");
    accept(rawToken(accepted), user()).andExpect(status().isOk());
    expire(older);
    jdbc.sql("update org_invites set created_at = created_at - interval '1 hour' where id = :id")
        .param("id", older)
        .update();

    list(f.org(), f.admin())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].id").value(newer))
        .andExpect(jsonPath("$[0].expired").value(false))
        .andExpect(jsonPath("$[1].id").value(older))
        .andExpect(jsonPath("$[1].expired").value(true))
        .andExpect(jsonPath("$[1].invitedByLogin").value(f.admin().getLogin()));
  }

  @Test
  void list_byEditorOrViewer_returns403_andNonMember404() throws Exception {
    Fixture f = newOrg();
    createPending(f, "x@example.dev", "EDITOR");

    list(f.org(), f.editor()).andExpect(status().isForbidden());
    list(f.org(), f.viewer()).andExpect(status().isForbidden());
    list(f.org(), f.outsider())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("organization not found"));
  }

  // ---- resend ------------------------------------------------------------------------------

  @Test
  void resend_pending_emitsInviteCreatedAgain_sameToken() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "resend@example.dev", "EDITOR");
    String tokenEncBefore = tokenEnc(iid);

    resend(iid, f.admin()).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(iid));

    assertThat(tokenEnc(iid)).isEqualTo(tokenEncBefore);
    assertThat(outboxCount(f.org(), "InviteCreated")).isEqualTo(2);
    List<String> inviteIds =
        jdbc
            .sql(
                "select payload::text from outbox_events where org_id = :org and type = 'InviteCreated'")
            .param("org", f.org().getId())
            .query(String.class)
            .list()
            .stream()
            .map(payload -> (String) JsonPath.read(payload, "$.data.inviteId"))
            .toList();
    assertThat(inviteIds).containsOnly(iid);
  }

  @Test
  void resend_expired_renewsExpiry() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "renew@example.dev", "EDITOR");
    expire(iid);

    resend(iid, f.admin()).andExpect(status().isOk()).andExpect(jsonPath("$.expired").value(false));
    assertThat(
            jdbc.sql("select expires_at > now() from org_invites where id = :id")
                .param("id", iid)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  @Test
  void resend_accepted_returns410() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "gone@example.dev", "EDITOR");
    accept(rawToken(iid), user()).andExpect(status().isOk());

    resend(iid, f.admin()).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("GONE"));
  }

  // ---- cancel ------------------------------------------------------------------------------

  @Test
  void cancel_deletesRow_returns204() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "cancel@example.dev", "EDITOR");

    cancel(iid, f.admin()).andExpect(status().isNoContent());

    assertThat(pendingCount(f.org())).isZero();
  }

  @Test
  void cancel_accepted_returns409() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "taken@example.dev", "EDITOR");
    accept(rawToken(iid), user()).andExpect(status().isOk());

    cancel(iid, f.admin())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"));
    assertThat(
            jdbc.sql("select accepted_at is not null from org_invites where id = :id")
                .param("id", iid)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  @Test
  void adminOnly_createResendAndCancel_returns403ForEditor() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "admins@example.dev", "EDITOR");
    int outboxBefore = outboxCount(f.org(), "InviteCreated");

    resend(iid, f.editor()).andExpect(status().isForbidden());
    cancel(iid, f.editor()).andExpect(status().isForbidden());
    cancel(iid, f.viewer()).andExpect(status().isForbidden());

    assertThat(pendingCount(f.org())).isOne();
    assertThat(outboxCount(f.org(), "InviteCreated")).isEqualTo(outboxBefore);
  }

  @Test
  void nonMemberOfInviteOrg_resendAndCancel_return404InviteNotFound() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "private@example.dev", "EDITOR");

    resend(iid, f.outsider())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("invite not found"));
    cancel(iid, f.outsider())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("invite not found"));
    assertThat(pendingCount(f.org())).isOne();
  }

  @Test
  void unknownInvite_resendAndCancel_return404InviteNotFound() throws Exception {
    Fixture f = newOrg();

    resend(UNKNOWN_INVITE, f.admin())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("invite not found"));
    cancel(UNKNOWN_INVITE, f.admin())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("invite not found"));
  }

  // ---- accept ------------------------------------------------------------------------------

  @Test
  void accept_createsManualMember() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "joiner@example.dev", "EDITOR");
    User invitee = user();

    accept(rawToken(iid), invitee).andExpect(status().isOk());

    OrgMember member =
        orgMembers.findById(new OrgMemberId(f.org().getId(), invitee.getId())).orElseThrow();
    assertThat(member.getRole()).isEqualTo(EDITOR);
    assertThat(member.getRoleSource()).isEqualTo(RoleSource.MANUAL);
    assertThat(
            jdbc.sql("select accepted_by from org_invites where id = :id")
                .param("id", iid)
                .query(String.class)
                .single())
        .isEqualTo(invitee.getId());
    assertThat(
            jdbc.sql("select accepted_at is not null from org_invites where id = :id")
                .param("id", iid)
                .query(Boolean.class)
                .single())
        .isTrue();
    assertThat(tokenEnc(iid)).isNull();
  }

  @Test
  void accept_response_has_orgId_and_role() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "joiner@example.dev", "VIEWER");

    accept(rawToken(iid), user())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.orgId").value(f.org().getId()))
        .andExpect(jsonPath("$.role").value("VIEWER"));
  }

  @Test
  void accept_unknownToken_returns404() throws Exception {
    newOrg();

    accept(UNKNOWN_TOKEN, user())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("invite not found"));
  }

  @Test
  void accept_withoutSession_returns401() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "joiner@example.dev", "EDITOR");

    mvc.perform(post(ACCEPT, rawToken(iid)).with(csrf()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    assertThat(
            jdbc.sql("select accepted_at is null from org_invites where id = :id")
                .param("id", iid)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  @Test
  void accept_expired_returns410() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "late@example.dev", "EDITOR");
    String token = rawToken(iid);
    expire(iid);

    accept(token, user()).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("GONE"));
    assertThat(orgMembers.findByOrgId(f.org().getId())).hasSize(3);
  }

  @Test
  void accept_alreadyAccepted_returns410() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "once@example.dev", "EDITOR");
    String token = rawToken(iid);
    accept(token, user()).andExpect(status().isOk());

    accept(token, user()).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("GONE"));
  }

  @Test
  void acceptedInvite_cannotBeReused() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "reuse@example.dev", "EDITOR");
    String token = rawToken(iid);
    accept(token, user()).andExpect(status().isOk());
    User second = user();

    accept(token, second).andExpect(status().isGone());

    assertThat(orgMembers.findById(new OrgMemberId(f.org().getId(), second.getId()))).isEmpty();
  }

  @Test
  void accept_alreadyMember_returns409_andInviteStaysPending() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "member@example.dev", "VIEWER");
    String token = rawToken(iid);

    accept(token, f.editor())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.orgId").value(f.org().getId()));

    assertThat(
            jdbc.sql("select accepted_at is null from org_invites where id = :id")
                .param("id", iid)
                .query(Boolean.class)
                .single())
        .isTrue();
    assertThat(tokenEnc(iid)).isNotNull();
    assertThat(orgMembers.findById(new OrgMemberId(f.org().getId(), f.editor().getId())))
        .hasValueSatisfying(member -> assertThat(member.getRole()).isEqualTo(EDITOR));
  }

  @Test
  void accept_emailNeedNotMatchGitHubEmail() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "a@x.dev", "EDITOR");
    User invitee =
        users.save(
            new User(
                null,
                ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE),
                "u" + lower(Ids.newUlid()),
                null,
                "b@y.dev",
                "https://avatars.example.com/x"));
    userIds.add(invitee.getId());

    accept(rawToken(iid), invitee).andExpect(status().isOk());
  }

  @Test
  void accept_twoConcurrentAccepts_oneWins() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "race@example.dev", "EDITOR");
    String token = rawToken(iid);
    List<User> racers = List.of(user(), user());
    CountDownLatch startGate = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(racers.size());
    try {
      List<Future<Integer>> statuses = new ArrayList<>();
      for (User racer : racers) {
        statuses.add(
            pool.submit(() -> {
              startGate.await();
              return accept(token, racer).andReturn().getResponse().getStatus();
            }));
      }
      startGate.countDown();
      List<Integer> results = new ArrayList<>();
      for (Future<Integer> status : statuses) {
        results.add(status.get(60, TimeUnit.SECONDS));
      }
      assertThat(results).containsExactlyInAnyOrder(200, 410);
    } finally {
      pool.shutdownNow();
    }
    long members =
        racers.stream()
            .filter(racer -> orgMembers.existsById(new OrgMemberId(f.org().getId(), racer.getId())))
            .count();
    assertThat(members).isOne();
  }

  // ---- flags -------------------------------------------------------------------------------

  @Test
  void flagOff_returns404_onEveryRoute() throws Exception {
    Fixture f = newOrg();
    String iid = createPending(f, "off@example.dev", "EDITOR");
    String token = rawToken(iid);
    flags.set(INVITES, false);

    list(f.org(), f.admin())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("organization not found"));
    createInvite(f, f.admin(), "other@example.dev", "EDITOR")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("organization not found"));
    resend(iid, f.admin())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("invite not found"));
    cancel(iid, f.admin())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("invite not found"));
    accept(token, user())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("invite not found"));

    assertThat(pendingCount(f.org())).isOne();
  }

  @Test
  void flagOnForAllowlistedOrgOnly_resendAndAccept_work() throws Exception {
    Fixture allowed = newOrg();
    Fixture other = newOrg();
    String allowedInvite = createPending(allowed, "in@example.dev", "EDITOR");
    String otherInvite = createPending(other, "out@example.dev", "EDITOR");
    String otherToken = rawToken(otherInvite);
    flags.allowOrgs(INVITES, allowed.org().getId());

    resend(allowedInvite, allowed.admin()).andExpect(status().isOk());
    accept(rawToken(allowedInvite), user()).andExpect(status().isOk());
    resend(otherInvite, other.admin())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("invite not found"));
    accept(otherToken, user())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("invite not found"));
    assertThat(
            jdbc.sql("select accepted_at is null from org_invites where id = :id")
                .param("id", otherInvite)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  // ---- fixtures and helpers ----------------------------------------------------------------

  private Fixture newOrg() {
    String slug = "inv01" + lower(Ids.newUlid());
    Organization org =
        organizations.save(new Organization(null, null, slug, slug, slug, false, null));
    orgIds.add(org.getId());
    User admin = user();
    User editor = user();
    User viewer = user();
    orgMembers.save(new OrgMember(org.getId(), admin.getId(), ADMIN, RoleSource.SYNC));
    orgMembers.save(new OrgMember(org.getId(), editor.getId(), EDITOR, RoleSource.SYNC));
    orgMembers.save(new OrgMember(org.getId(), viewer.getId(), VIEWER, RoleSource.SYNC));
    return new Fixture(org, admin, editor, viewer, user());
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

  private ResultActions createInvite(Fixture f, User actor, String email, String role)
      throws Exception {
    return mvc.perform(
        post(CREATE, f.org().getId())
            .with(csrf())
            .with(signedInAs(actor))
            .contentType(APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"role\":\"" + role + "\"}"));
  }

  /** Creates an invite as the admin and returns its id. */
  private String createPending(Fixture f, String email, String role) throws Exception {
    String body =
        createInvite(f, f.admin(), email, role)
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(body, "$.id");
  }

  private ResultActions list(Organization org, User actor) throws Exception {
    return mvc.perform(get(CREATE, org.getId()).with(signedInAs(actor)));
  }

  private ResultActions resend(String inviteId, User actor) throws Exception {
    return mvc.perform(post(RESEND, inviteId).with(csrf()).with(signedInAs(actor)));
  }

  private ResultActions cancel(String inviteId, User actor) throws Exception {
    return mvc.perform(delete(CANCEL, inviteId).with(csrf()).with(signedInAs(actor)));
  }

  private ResultActions accept(String token, User actor) throws Exception {
    return mvc.perform(post(ACCEPT, token).with(csrf()).with(signedInAs(actor)));
  }

  /** The raw token, decrypted from the row the way INV-02 will read it. */
  private String rawToken(String inviteId) {
    return cipher.decrypt(
        tokenEnc(inviteId), new SecretContext("org_invites", "token_enc", inviteId));
  }

  private String tokenEnc(String inviteId) {
    return jdbc.sql("select token_enc from org_invites where id = :id")
        .param("id", inviteId)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  /** Moves an invite's expiry into the past. */
  private void expire(String inviteId) {
    jdbc.sql("update org_invites set expires_at = now() - interval '1 second' where id = :id")
        .param("id", inviteId)
        .update();
  }

  private int pendingCount(Organization org) {
    return jdbc.sql("select count(*) from org_invites where org_id = :org and accepted_at is null")
        .param("org", org.getId())
        .query(Integer.class)
        .single();
  }

  private int outboxCount(Organization org, String type) {
    return jdbc.sql("select count(*) from outbox_events where org_id = :org and type = :type")
        .param("org", org.getId())
        .param("type", type)
        .query(Integer.class)
        .single();
  }

  private static String sha256Hex(String value) throws Exception {
    byte[] digest =
        MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(digest);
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
