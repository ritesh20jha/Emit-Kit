package dev.emitkit.api.tokens;

import static dev.emitkit.common.flags.FeatureFlag.API_TOKENS;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.domain.ApiToken;
import dev.emitkit.domain.ApiTokenRepository;
import dev.emitkit.domain.OAuthAccountRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * TOK-01 (task 3): the API token admin endpoints, behind the API_TOKENS flag. Runs against Postgres
 * and Redis. Plaintext tokens are checked to appear only in the create response.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class TOK01TokensIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TOKENS = "/api/v1/orgs/{orgId}/tokens";
  private static final String TOKEN = "/api/v1/tokens/{tid}";
  private static final String PLAIN_TOKEN = "ek_[0-9A-Za-z]{8}_[0-9A-Za-z]{32}";
  private static final String CI_BODY = "{\"name\":\"ci\",\"scopes\":[\"runs:trigger\"]}";

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private FlagSwitch flags;
  @Autowired private JdbcClient jdbc;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private OAuthAccountRepository oauth;
  @Autowired private ApiTokenRepository tokens;

  private User admin;
  private User editor;
  private User outsider;
  private Organization acme;
  private Organization beta;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(API_TOKENS, true);
    // audit_events is append-only, so its rows stay; each test reads only its own org's rows.
    jdbc.sql("delete from api_tokens").update();
    orgMembers.deleteAll();
    organizations.deleteAll();
    oauth.deleteAll();
    users.deleteAll();
    admin = user(1, "admin");
    editor = user(2, "editor");
    outsider = user(3, "outsider");
    acme = org("acme");
    beta = org("beta");
    member(acme, admin, ADMIN);
    member(acme, editor, EDITOR);
    member(beta, outsider, ADMIN);
  }

  @Test
  void create_returns201_withPlaintextOnce() throws Exception {
    createAs(acme, admin, CI_BODY)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.token").value(matchesPattern(PLAIN_TOKEN)))
        .andExpect(jsonPath("$.id").isNotEmpty())
        .andExpect(jsonPath("$.name").value("ci"))
        .andExpect(jsonPath("$.prefix").isNotEmpty())
        .andExpect(jsonPath("$.scopes[0]").value("runs:trigger"))
        .andExpect(jsonPath("$.createdAt").isNotEmpty())
        .andExpect(jsonPath("$.expiresAt").value(nullValue()));
  }

  @Test
  void plaintextShownOnlyOnCreate() throws Exception {
    JsonNode created = createdBody(acme, admin, CI_BODY);
    String token = created.get("token").textValue();
    String id = created.get("id").textValue();

    String list =
        mvc.perform(get(TOKENS, acme.getId()).with(signedInAs(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].token").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(list).doesNotContain(token);

    Map<String, Object> row =
        jdbc.sql("select * from api_tokens where id = :id").param("id", id).query().singleRow();
    assertThat(row.get("token_hash")).isEqualTo(TokenGenerator.hash(token));
    assertThat(row.values()).doesNotContain(token);
    assertThat(auditRowsText(acme.getId())).doesNotContain(token);
  }

  @Test
  void list_excludesRevoked_andNeverReturnsHash() throws Exception {
    String keep = createdBody(acme, admin, CI_BODY).get("id").textValue();
    String revoke = createdBody(acme, admin, CI_BODY).get("id").textValue();
    deleteAs(revoke, admin).andExpect(status().isNoContent());

    String list =
        mvc.perform(get(TOKENS, acme.getId()).with(signedInAs(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(keep))
            .andExpect(jsonPath("$[0].token").doesNotExist())
            .andExpect(jsonPath("$[0].tokenHash").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(list).doesNotContain("tokenHash").doesNotContain("token_hash");
  }

  @Test
  void revoke_returns204_setsRevokedAt() throws Exception {
    String id = createdBody(acme, admin, CI_BODY).get("id").textValue();

    deleteAs(id, admin).andExpect(status().isNoContent());

    assertThat(tokens.findById(id).orElseThrow().getRevokedAt()).isNotNull();
  }

  @Test
  void revokeTwice_returns204() throws Exception {
    String id = createdBody(acme, admin, CI_BODY).get("id").textValue();
    deleteAs(id, admin).andExpect(status().isNoContent());
    Instant firstRevoke = tokens.findById(id).orElseThrow().getRevokedAt();

    deleteAs(id, admin).andExpect(status().isNoContent());

    // The second revoke keeps the first time, and records another token.revoke row.
    assertThat(tokens.findById(id).orElseThrow().getRevokedAt()).isEqualTo(firstRevoke);
    assertThat(auditRows(acme.getId(), "token.revoke")).hasSize(2);
  }

  @Test
  void unknownScope_returns400() throws Exception {
    createAs(acme, admin, "{\"name\":\"ci\",\"scopes\":[\"admin:everything\"]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(tokenCount(acme)).isZero();
  }

  @Test
  void emptyScopes_returns400() throws Exception {
    createAs(acme, admin, "{\"name\":\"ci\",\"scopes\":[]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(tokenCount(acme)).isZero();
  }

  @Test
  void duplicateScopes_areDeduplicatedInRequestOrder() throws Exception {
    createAs(
            acme,
            admin,
            "{\"name\":\"ci\",\"scopes\":[\"runs:read\",\"specs:read\",\"runs:read\"]}")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.scopes.length()").value(2))
        .andExpect(jsonPath("$.scopes[0]").value("runs:read"))
        .andExpect(jsonPath("$.scopes[1]").value("specs:read"));
  }

  @Test
  void blankName_returns400() throws Exception {
    for (String name : List.of("", "   ")) {
      createAs(acme, admin, "{\"name\":\"" + name + "\",\"scopes\":[\"runs:trigger\"]}")
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(tokenCount(acme)).isZero();
  }

  @Test
  void expiresAtInPast_returns400() throws Exception {
    createAs(
            acme,
            admin,
            "{\"name\":\"ci\",\"scopes\":[\"runs:trigger\"],"
                + "\"expiresAt\":\"2020-01-01T00:00:00Z\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(tokenCount(acme)).isZero();
  }

  @Test
  void expiresAtInFuture_isKeptInResponse() throws Exception {
    String expiry =
        Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.SECONDS).toString();

    createAs(
            acme,
            admin,
            "{\"name\":\"ci\",\"scopes\":[\"runs:trigger\"],\"expiresAt\":\"" + expiry + "\"}")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.expiresAt").value(expiry));
  }

  @Test
  void createdAt_inCreateResponse_matchesListedCreatedAt() throws Exception {
    JsonNode created = createdBody(acme, admin, CI_BODY);
    String createdAt = created.get("createdAt").textValue();
    // The response carries microseconds at most, the precision Postgres stores.
    assertThat(Instant.parse(createdAt).getNano() % 1_000).isZero();

    JsonNode list =
        JSON.readTree(
            mvc.perform(get(TOKENS, acme.getId()).with(signedInAs(admin)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    assertThat(list.get(0).get("id").textValue()).isEqualTo(created.get("id").textValue());
    assertThat(list.get(0).get("createdAt").textValue()).isEqualTo(createdAt);
  }

  @Test
  void editorRole_returns403() throws Exception {
    createAs(acme, editor, CI_BODY)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    mvc.perform(get(TOKENS, acme.getId()).with(signedInAs(editor)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    String id = seedToken(acme, admin).getId();
    deleteAs(id, editor)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    assertThat(tokens.findById(id).orElseThrow().getRevokedAt()).isNull();
  }

  @Test
  void tokenForOtherOrg_revoke_returns404() throws Exception {
    String id = seedToken(acme, admin).getId();

    deleteAs(id, outsider)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("token not found"));
    assertThat(tokens.findById(id).orElseThrow().getRevokedAt()).isNull();

    // An unknown id answers the same way, so a 404 never shows that a token exists.
    deleteAs("01ZZZZZZZZZZZZZZZZZZZZZZZZ", outsider)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("token not found"));
  }

  @Test
  void auditRecordsCreateAndRevoke_withoutSecret() throws Exception {
    JsonNode created =
        createdBody(acme, admin, "{\"name\":\"ci\",\"scopes\":[\"runs:trigger\",\"specs:read\"]}");
    String id = created.get("id").textValue();
    deleteAs(id, admin).andExpect(status().isNoContent());

    List<Map<String, Object>> creates = auditRows(acme.getId(), "token.create");
    assertThat(creates).hasSize(1);
    assertThat(creates.get(0).get("target_type")).isEqualTo("api_token");
    assertThat(creates.get(0).get("target_id")).isEqualTo(id);
    Map<String, Object> createMetadata = metadataOf(creates.get(0));
    assertThat(createMetadata.keySet()).containsExactlyInAnyOrder("name", "scopes");
    assertThat(createMetadata.get("name")).isEqualTo("ci");

    List<Map<String, Object>> revokes = auditRows(acme.getId(), "token.revoke");
    assertThat(revokes).hasSize(1);
    assertThat(revokes.get(0).get("target_type")).isEqualTo("api_token");
    assertThat(revokes.get(0).get("target_id")).isEqualTo(id);
    assertThat(metadataOf(revokes.get(0))).isEmpty();

    assertThat(auditRowsText(acme.getId())).doesNotContain(created.get("token").textValue());
  }

  @Test
  void flagOff_returns404() throws Exception {
    String id = seedToken(acme, admin).getId();
    flags.set(API_TOKENS, false);

    mvc.perform(get(TOKENS, acme.getId()).with(signedInAs(admin))).andExpect(status().isNotFound());
    deleteAs(id, admin)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("token not found"));
    assertThat(tokens.findById(id).orElseThrow().getRevokedAt()).isNull();
  }

  @Test
  void flagAllowlistedForOtherOrg_returns404() throws Exception {
    flags.set(API_TOKENS, false);
    flags.allowOrgs(API_TOKENS, beta.getId());

    mvc.perform(get(TOKENS, acme.getId()).with(signedInAs(admin))).andExpect(status().isNotFound());
    mvc.perform(get(TOKENS, beta.getId()).with(signedInAs(outsider))).andExpect(status().isOk());
  }

  @Test
  void openApi_documentsTokenEndpoints() throws Exception {
    mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        // Paths are relative to the single server, which is /api/v1 (see OpenApiConfig).
        .andExpect(jsonPath("$.servers[0].url").value("/api/v1"))
        .andExpect(jsonPath("$.paths['/orgs/{orgId}/tokens'].get").isNotEmpty())
        .andExpect(jsonPath("$.paths['/orgs/{orgId}/tokens'].post").isNotEmpty())
        .andExpect(jsonPath("$.paths['/tokens/{tid}'].delete").isNotEmpty())
        .andExpect(jsonPath("$.components.schemas.CreateTokenRequest").isNotEmpty())
        .andExpect(jsonPath("$.components.schemas.TokenResponse").isNotEmpty())
        .andExpect(jsonPath("$.components.schemas.CreateTokenResponse").isNotEmpty());
  }

  private ResultActions createAs(Organization org, User user, String body) throws Exception {
    return mvc.perform(
        post(TOKENS, org.getId())
            .with(csrf())
            .with(signedInAs(user))
            .contentType("application/json")
            .content(body));
  }

  private JsonNode createdBody(Organization org, User user, String body) throws Exception {
    String json =
        createAs(org, user, body)
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JSON.readTree(json);
  }

  private ResultActions deleteAs(String tokenId, User user) throws Exception {
    return mvc.perform(delete(TOKEN, tokenId).with(csrf()).with(signedInAs(user)));
  }

  private ApiToken seedToken(Organization org, User creator) {
    TokenGenerator.GeneratedToken generated = TokenGenerator.generate();
    return tokens.save(
        new ApiToken(
            null,
            org.getId(),
            "seeded",
            generated.hash(),
            generated.prefix(),
            List.of("runs:read"),
            creator.getId(),
            Instant.now(),
            null));
  }

  private long tokenCount(Organization org) {
    return jdbc.sql("select count(*) from api_tokens where org_id = :org")
        .param("org", org.getId())
        .query(Long.class)
        .single();
  }

  private List<Map<String, Object>> auditRows(String orgId, String action) {
    return jdbc.sql(
            "select target_type, target_id, metadata::text as metadata from audit_events"
                + " where org_id = :org and action = :action order by created_at")
        .param("org", orgId)
        .param("action", action)
        .query()
        .listOfRows();
  }

  private String auditRowsText(String orgId) {
    return jdbc.sql(
            "select action, target_type, target_id, metadata::text as metadata from audit_events"
                + " where org_id = :org")
        .param("org", orgId)
        .query()
        .listOfRows()
        .toString();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> metadataOf(Map<String, Object> row) {
    return JSON.readValue((String) row.get("metadata"), Map.class);
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }

  private User user(long githubId, String login) {
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/u/" + githubId));
  }

  private Organization org(String slug) {
    return organizations.save(new Organization(null, null, "vcs-" + slug, slug, slug, false, null));
  }

  private void member(Organization org, User user, Role role) {
    orgMembers.save(new OrgMember(org.getId(), user.getId(), role, RoleSource.SYNC));
  }
}
