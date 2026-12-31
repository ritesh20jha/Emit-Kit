package dev.emitkit.api.notifications;

import static dev.emitkit.common.flags.FeatureFlag.NOTIFICATIONS;
import static dev.emitkit.domain.NotificationChannelKind.DISCORD;
import static dev.emitkit.domain.NotificationChannelKind.EMAIL;
import static dev.emitkit.domain.NotificationChannelKind.SLACK;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.NotificationChannel;
import dev.emitkit.domain.NotificationChannelKind;
import dev.emitkit.domain.NotificationChannelRepository;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationRule;
import dev.emitkit.domain.NotificationRuleRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * NTF-03 task 2: notification channel CRUD, send-test and audit. Targets are validated before they
 * are stored, encrypted against their row, and answered only as a masked form. Behind {@code
 * NOTIFICATIONS} and {@code MEMBER_ROLE_EDIT} (ADMIN only). Audit rows cannot be deleted, so each
 * test works on fresh organizations and selects rows by their ids.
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
class NTF03ChannelsIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String CHANNELS = "/api/v1/orgs/{orgId}/notification-channels";
  private static final String CHANNEL = "/api/v1/orgs/{orgId}/notification-channels/{cid}";
  private static final String TEST_SEND = "/api/v1/orgs/{orgId}/notification-channels/{cid}/test";
  private static final String SLACK_URL = "https://hooks.slack.com/services/T000/B000/xxxx";
  private static final String ROTATED_SLACK_URL = "https://hooks.slack.com/services/T111/B111/yyyy";
  private static final String TARGET_ENC = "target_enc";
  private static final String ACTION = "notification.channel_update";

  @Autowired private MockMvc mvc;
  @Autowired private SecretCipher cipher;
  @Autowired private OrganizationRepository organizations;
  @Autowired private UserRepository users;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private NotificationChannelRepository channels;
  @Autowired private NotificationRuleRepository rules;
  @Autowired private FlagSwitch flags;
  @Autowired private JdbcClient jdbc;

  private final List<String> orgIds = new ArrayList<>();

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(NOTIFICATIONS, true);
  }

  /** Channels, rules and outbox rows reference the organization, so they go first. */
  @AfterEach
  void tearDown() {
    for (String orgId : orgIds) {
      jdbc.sql("delete from outbox_events where org_id = :org").param("org", orgId).update();
      jdbc.sql("delete from notification_rules where org_id = :org").param("org", orgId).update();
      jdbc.sql("delete from notification_channels where org_id = :org")
          .param("org", orgId)
          .update();
      jdbc.sql("delete from org_members where org_id = :org").param("org", orgId).update();
      jdbc.sql("delete from organizations where id = :org").param("org", orgId).update();
    }
    orgIds.clear();
  }

  // ---- target validation and storage (task 1) -----------------------------------------------

  @Test
  void slackTarget_httpScheme_400() {
    assertInvalid(SLACK, "http://hooks.slack.com/services/T000/B000/xxxx");
  }

  @Test
  void slackTarget_wrongHost_400() {
    assertInvalid(SLACK, "https://evil.example.com/services/T000/B000/xxxx");
  }

  @Test
  void discordTarget_wrongPath_400() {
    assertInvalid(DISCORD, "https://discord.com/api/other/123/abc");
  }

  @Test
  void emailTarget_elevenAddresses_400() {
    String eleven =
        IntStream.rangeClosed(1, 11)
            .mapToObj(i -> "a" + i + "@x.com")
            .collect(Collectors.joining(","));

    assertInvalid(EMAIL, eleven);
  }

  @Test
  void emailTarget_normalisedAndFullyShown() {
    String stored = NotificationTargets.normalise(EMAIL, " a@x.com , b@y.org ");

    assertThat(stored).isEqualTo("a@x.com,b@y.org");
    assertThat(NotificationTargets.mask(EMAIL, stored)).isEqualTo("a@x.com,b@y.org");
  }

  @Test
  void webhookTarget_storedEncrypted_responseMaskedToHost() {
    String orgId = newOrg();
    User user = newUser();
    String plaintext = NotificationTargets.normalise(SLACK, " " + SLACK_URL + " ");
    String id = Ids.newUlid();
    String targetEnc =
        cipher.encrypt(plaintext, new SecretContext("notification_channels", TARGET_ENC, id));
    channels.save(
        new NotificationChannel(id, orgId, SLACK, "Release room", targetEnc, true, user.getId()));

    NotificationChannel stored = channels.findById(id).orElseThrow();

    assertThat(stored.getTargetEnc()).isNotEqualTo(plaintext);
    assertThat(
            cipher.decrypt(
                stored.getTargetEnc(), new SecretContext("notification_channels", TARGET_ENC, id)))
        .isEqualTo(plaintext);
    assertThat(NotificationTargets.mask(SLACK, plaintext)).isEqualTo("hooks.slack.com/…");
  }

  // ---- webhook hardening (review carry-over) -----------------------------------------------

  @Test
  void slackTarget_userInfo_400() {
    assertInvalid(SLACK, "https://user:pw@hooks.slack.com/services/T000/B000/xxxx");
  }

  @Test
  void slackTarget_explicitPort_400() {
    assertInvalid(SLACK, "https://hooks.slack.com:8443/services/T000/B000/xxxx");
  }

  @Test
  void discordTarget_dotSegments_400() {
    assertInvalid(DISCORD, "https://discord.com/api/webhooks/123/../../evil");
    assertInvalid(DISCORD, "https://discord.com/api/webhooks/123/%2e%2e/evil");
  }

  @Test
  void webhookTarget_schemeAndHostLowercased() {
    String stored = NotificationTargets.normalise(SLACK, "HTTPS://HOOKS.SLACK.COM/services/x");

    assertThat(stored).isEqualTo("https://hooks.slack.com/services/x");
    assertThat(NotificationTargets.mask(SLACK, stored)).isEqualTo("hooks.slack.com/…");
  }

  @Test
  void invalidTarget_messageNeverEchoesTarget() {
    String leaky = "http://user:s3cret@hooks.slack.com/services/T000/B000/xxxx";

    assertThatThrownBy(() -> NotificationTargets.normalise(SLACK, leaky))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> assertThat(e.getMessage()).doesNotContain("s3cret").doesNotContain("T000"));
  }

  // ---- create -------------------------------------------------------------------------------

  @Test
  void create_201_returnsMaskedChannel() throws Exception {
    Team t = newTeam();

    String created =
        createChannel(t.orgId(), t.admin(), slackBody("Release room"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.kind").value("SLACK"))
            .andExpect(jsonPath("$.name").value("Release room"))
            .andExpect(jsonPath("$.enabled").value(true))
            .andExpect(jsonPath("$.target").value("hooks.slack.com/…"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String cid = json(created).get("id").asText();
    assertThat(json(created).get("lastError").isNull()).isTrue();
    assertThat(json(created).get("lastErrorAt").isNull()).isTrue();
    assertNoFullWebhook(created);

    String listed =
        list(t.orgId(), t.admin())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value(cid))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertNoFullWebhook(listed);

    String patched =
        patchChannel(t.orgId(), t.admin(), cid, "{\"name\":\"Renamed\"}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.target").value("hooks.slack.com/…"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertNoFullWebhook(patched);
  }

  @Test
  void create_invalidBody_400_storesNothing() throws Exception {
    Team t = newTeam();
    List<String> bodies =
        List.of(
            "{\"name\":\"Release room\",\"target\":\"" + SLACK_URL + "\"}",
            "{\"kind\":null,\"name\":\"Release room\",\"target\":\"" + SLACK_URL + "\"}",
            "{\"kind\":\"SLACK\",\"name\":\" \",\"target\":\"" + SLACK_URL + "\"}",
            "{\"kind\":\"SLACK\",\"name\":\"Release room\",\"target\":\" \"}");

    for (String body : bodies) {
      createChannel(t.orgId(), t.admin(), body)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(channelCount(t.orgId())).isZero();
  }

  // ---- patch and delete ---------------------------------------------------------------------

  @Test
  void patch_absentFieldsUnchanged() throws Exception {
    Team t = newTeam();
    String cid = createdId(t.orgId(), t.admin(), slackBody("Release room"));

    patchChannel(t.orgId(), t.admin(), cid, "{\"name\":\"Renamed\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Renamed"))
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.target").value("hooks.slack.com/…"));
    patchChannel(t.orgId(), t.admin(), cid, "{\"enabled\":false}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Renamed"))
        .andExpect(jsonPath("$.enabled").value(false));
    assertThat(storedTarget(cid)).isEqualTo(SLACK_URL);

    patchChannel(t.orgId(), t.admin(), cid, "{\"target\":\"" + ROTATED_SLACK_URL + "\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Renamed"))
        .andExpect(jsonPath("$.enabled").value(false));
    assertThat(storedTarget(cid)).isEqualTo(ROTATED_SLACK_URL);
  }

  @Test
  void patch_withKind_400() throws Exception {
    Team t = newTeam();
    String cid = createdId(t.orgId(), t.admin(), slackBody("Release room"));

    patchChannel(t.orgId(), t.admin(), cid, "{\"kind\":\"EMAIL\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    patchChannel(t.orgId(), t.admin(), cid, "{\"name\":\" \"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    patchChannel(t.orgId(), t.admin(), cid, "{\"target\":\"http://hooks.slack.com/services/x\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(kindOf(cid)).isEqualTo("SLACK");
    assertThat(storedTarget(cid)).isEqualTo(SLACK_URL);
  }

  @Test
  void delete_cascadesRules() throws Exception {
    Team t = newTeam();
    String cid = createdId(t.orgId(), t.admin(), slackBody("Release room"));
    rules.save(new NotificationRule(null, t.orgId(), null, NotificationEvent.RUN_FAILED, cid));

    deleteChannel(t.orgId(), t.admin(), cid).andExpect(status().isNoContent());

    assertThat(channelCount(t.orgId())).isZero();
    assertThat(ruleCount(cid)).isZero();
  }

  // ---- send test ----------------------------------------------------------------------------

  @Test
  void test_202_writesOneTestNotificationToOutbox() throws Exception {
    Team t = newTeam();
    String cid = createdId(t.orgId(), t.admin(), slackBody("Release room"));
    patchChannel(t.orgId(), t.admin(), cid, "{\"enabled\":false}").andExpect(status().isOk());

    sendTest(t.orgId(), t.admin(), cid)
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.status").value("queued"));

    List<JsonNode> events = testEventsFor(t.orgId());
    assertThat(events).hasSize(1);
    JsonNode data = events.get(0).get("data");
    assertThat(data.get("channelId").asText()).isEqualTo(cid);
    assertThat(data.get("requestedByUserId").asText()).isEqualTo(t.admin().getId());
    assertThat(events.get(0).get("orgId").asText()).isEqualTo(t.orgId());
  }

  // ---- isolation, authorization, flag -------------------------------------------------------

  @Test
  void channelOfOtherOrg_404() throws Exception {
    Team mine = newTeam();
    Team other = newTeam();
    String foreignId = createdId(other.orgId(), other.admin(), slackBody("Theirs"));

    patchChannel(mine.orgId(), mine.admin(), foreignId, "{\"name\":\"stolen\"}")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    deleteChannel(mine.orgId(), mine.admin(), foreignId).andExpect(status().isNotFound());
    sendTest(mine.orgId(), mine.admin(), foreignId).andExpect(status().isNotFound());

    assertThat(nameOf(foreignId)).isEqualTo("Theirs");
    assertThat(channelCount(other.orgId())).isEqualTo(1);
  }

  @Test
  void nonAdmin_403() throws Exception {
    Team t = newTeam();
    String cid = createdId(t.orgId(), t.admin(), slackBody("Release room"));

    for (User user : List.of(t.editor(), t.viewer())) {
      list(t.orgId(), user)
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value("FORBIDDEN"));
      createChannel(t.orgId(), user, slackBody("Other")).andExpect(status().isForbidden());
      patchChannel(t.orgId(), user, cid, "{\"name\":\"renamed\"}")
          .andExpect(status().isForbidden());
      sendTest(t.orgId(), user, cid).andExpect(status().isForbidden());
      deleteChannel(t.orgId(), user, cid).andExpect(status().isForbidden());
    }
    assertThat(channelCount(t.orgId())).isEqualTo(1);
    assertThat(nameOf(cid)).isEqualTo("Release room");
  }

  @Test
  void flagOff_404() throws Exception {
    Team t = newTeam();
    String cid = createdId(t.orgId(), t.admin(), slackBody("Release room"));
    flags.set(NOTIFICATIONS, false);

    // Both an admin and a non-admin see 404: the flag gate runs before the permission check.
    for (User user : List.of(t.admin(), t.editor())) {
      list(t.orgId(), user)
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"));
      createChannel(t.orgId(), user, slackBody("Other")).andExpect(status().isNotFound());
      patchChannel(t.orgId(), user, cid, "{\"name\":\"renamed\"}").andExpect(status().isNotFound());
      sendTest(t.orgId(), user, cid).andExpect(status().isNotFound());
      deleteChannel(t.orgId(), user, cid).andExpect(status().isNotFound());
    }
    assertThat(channelCount(t.orgId())).isEqualTo(1);
  }

  // ---- audit --------------------------------------------------------------------------------

  @Test
  void channelUpdate_auditMetadataHasNoTargetValue() throws Exception {
    Team t = newTeam();
    String cid = createdId(t.orgId(), t.admin(), slackBody("Release room"));
    patchChannel(t.orgId(), t.admin(), cid, "{\"target\":\"" + ROTATED_SLACK_URL + "\"}")
        .andExpect(status().isOk());
    deleteChannel(t.orgId(), t.admin(), cid).andExpect(status().isNoContent());

    List<Map<String, Object>> rows = channelAuditRows(cid);
    assertThat(rows).hasSize(3);
    for (Map<String, Object> row : rows) {
      assertThat(row)
          .containsEntry("org_id", t.orgId())
          .containsEntry("action", ACTION)
          .containsEntry("target_type", "notification_channel")
          .containsEntry("target_id", cid);
      assertThat((String) row.get("metadata"))
          .doesNotContain("hooks.slack.com")
          .doesNotContain("/services/");
    }
    assertThat(json((String) rows.get(0).get("metadata")).get("op").asText()).isEqualTo("create");
    assertThat(json((String) rows.get(0).get("metadata")).get("kind").asText()).isEqualTo("SLACK");
    JsonNode update = json((String) rows.get(1).get("metadata"));
    assertThat(update.get("op").asText()).isEqualTo("update");
    assertThat(update.get("changedFields").get(0).asText()).isEqualTo("target");
    assertThat(update.get("changedFields")).hasSize(1);
    assertThat(json((String) rows.get(2).get("metadata")).get("op").asText()).isEqualTo("delete");
  }

  // ---- contract -----------------------------------------------------------------------------

  @Test
  void schemaNames_matchRecordNames() throws Exception {
    JsonNode doc =
        json(
            mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());

    Set<String> schemas = new HashSet<>();
    doc.at("/components/schemas").propertyNames().forEach(schemas::add);
    assertThat(schemas)
        .contains("ChannelRequest", "ChannelPatchRequest", "ChannelResponse", "RuleDto");

    // The rules endpoints take and return a bare array of RuleDto, not a wrapper object.
    JsonNode rulesPath = doc.at("/paths").path("/orgs/{orgId}/notification-rules");
    for (JsonNode schema :
        List.of(
            rulesPath.at("/get/responses/200/content/application~1json/schema"),
            rulesPath.at("/put/requestBody/content/application~1json/schema"),
            rulesPath.at("/put/responses/200/content/application~1json/schema"))) {
      assertThat(schema.path("type").asText()).isEqualTo("array");
      assertThat(schema.at("/items/$ref").asText()).isEqualTo("#/components/schemas/RuleDto");
    }
  }

  @Test
  void targetNeverReturnedInFull_onAnyEndpoint() throws Exception {
    Team t = newTeam();
    String created =
        createChannel(t.orgId(), t.admin(), slackBody("Release room"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String cid = json(created).get("id").asText();

    List<String> bodies = new ArrayList<>();
    bodies.add(created);
    bodies.add(list(t.orgId(), t.admin()).andReturn().getResponse().getContentAsString());
    bodies.add(
        patchChannel(t.orgId(), t.admin(), cid, "{\"name\":\"Renamed\"}")
            .andReturn()
            .getResponse()
            .getContentAsString());
    bodies.add(sendTest(t.orgId(), t.admin(), cid).andReturn().getResponse().getContentAsString());
    for (String body : bodies) {
      assertNoFullWebhook(body);
    }
    // A rejected URL must not come back in its error either. The error text names the expected
    // path ("under /services/"), so only the rejected URL's own parts are checked here.
    String rejected =
        patchChannel(
                t.orgId(),
                t.admin(),
                cid,
                "{\"target\":\"http://hooks.slack.com/services/T9/B9/z\"}")
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(rejected).doesNotContain("T9/B9/z").doesNotContain("hooks.slack.com/services");
  }

  // ---- helpers ------------------------------------------------------------------------------

  private static void assertInvalid(NotificationChannelKind kind, String raw) {
    assertThatThrownBy(() -> NotificationTargets.normalise(kind, raw))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
  }

  /** A webhook body must never carry the full URL, only its masked host. */
  private static void assertNoFullWebhook(String body) {
    assertThat(body).doesNotContain("/services/").doesNotContain("T000/B000/xxxx");
  }

  private ResultActions createChannel(String orgId, User user, String body) throws Exception {
    return mvc.perform(
        post(CHANNELS, orgId)
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private String createdId(String orgId, User user, String body) throws Exception {
    String response =
        createChannel(orgId, user, body)
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json(response).get("id").asText();
  }

  private ResultActions list(String orgId, User user) throws Exception {
    return mvc.perform(get(CHANNELS, orgId).with(signedInAs(user)));
  }

  private ResultActions patchChannel(String orgId, User user, String cid, String body)
      throws Exception {
    return mvc.perform(
        patch(CHANNEL, orgId, cid)
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions deleteChannel(String orgId, User user, String cid) throws Exception {
    return mvc.perform(delete(CHANNEL, orgId, cid).with(csrf()).with(signedInAs(user)));
  }

  private ResultActions sendTest(String orgId, User user, String cid) throws Exception {
    return mvc.perform(post(TEST_SEND, orgId, cid).with(csrf()).with(signedInAs(user)));
  }

  private static String slackBody(String name) {
    return "{\"kind\":\"SLACK\",\"name\":\""
        + name
        + "\",\"target\":\""
        + SLACK_URL
        + "\",\"enabled\":true}";
  }

  private static JsonNode json(String text) {
    return JSON.readTree(text);
  }

  private String storedTarget(String cid) {
    String enc =
        jdbc.sql("select target_enc from notification_channels where id = :id")
            .param("id", cid)
            .query(String.class)
            .single();
    return cipher.decrypt(enc, new SecretContext("notification_channels", TARGET_ENC, cid));
  }

  private String kindOf(String cid) {
    return jdbc.sql("select kind from notification_channels where id = :id")
        .param("id", cid)
        .query(String.class)
        .single();
  }

  private String nameOf(String cid) {
    return jdbc.sql("select name from notification_channels where id = :id")
        .param("id", cid)
        .query(String.class)
        .single();
  }

  private int channelCount(String orgId) {
    return jdbc.sql("select count(*) from notification_channels where org_id = :org")
        .param("org", orgId)
        .query(Integer.class)
        .single();
  }

  private int ruleCount(String cid) {
    return jdbc.sql("select count(*) from notification_rules where channel_id = :id")
        .param("id", cid)
        .query(Integer.class)
        .single();
  }

  private List<JsonNode> testEventsFor(String orgId) {
    return jdbc
        .sql(
            "select payload::text from outbox_events where org_id = :org and type = 'TestNotification'"
                + " order by created_at, id")
        .param("org", orgId)
        .query(String.class)
        .list()
        .stream()
        .map(NTF03ChannelsIT::json)
        .toList();
  }

  private List<Map<String, Object>> channelAuditRows(String cid) {
    return jdbc.sql(
            "select org_id, action, target_type, target_id, metadata::text as metadata"
                + " from audit_events where target_id = :id and action = :action"
                + " order by created_at, id")
        .param("id", cid)
        .param("action", ACTION)
        .query()
        .listOfRows();
  }

  /** A fresh organization with one admin, one editor and one viewer. */
  private record Team(String orgId, User admin, User editor, User viewer) {}

  private Team newTeam() {
    String orgId = newOrg();
    User admin = newUser();
    User editor = newUser();
    User viewer = newUser();
    orgMembers.save(new OrgMember(orgId, admin.getId(), ADMIN, RoleSource.SYNC));
    orgMembers.save(new OrgMember(orgId, editor.getId(), EDITOR, RoleSource.SYNC));
    orgMembers.save(new OrgMember(orgId, viewer.getId(), VIEWER, RoleSource.SYNC));
    return new Team(orgId, admin, editor, viewer);
  }

  private String newOrg() {
    String orgId = Ids.newUlid();
    orgIds.add(orgId);
    organizations.save(
        new Organization(
            orgId, null, "vcs-" + orgId, "ntf03-" + orgId, "Channels IT", false, null));
    return orgId;
  }

  private User newUser() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    String login = "ntf03" + Ids.newUlid().toLowerCase();
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/" + login));
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
