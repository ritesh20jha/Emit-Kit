package dev.emitkit.api.auth;

import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.RunTrigger.MANUAL;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.jayway.jsonpath.JsonPath;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.access.Membership;
import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.auth.TokenAuthentication.TokenPrincipal;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.api.projects.SaveSpecRequest;
import dev.emitkit.api.runs.RunService;
import dev.emitkit.api.tokens.TokenGenerator;
import dev.emitkit.api.tokens.TokenScope;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.messaging.GenerationJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.ApiToken;
import dev.emitkit.domain.ApiTokenRepository;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunLog;
import dev.emitkit.domain.GenerationRunLogRepository;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OAuthAccountRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.vcs.GitBlob;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import jakarta.servlet.FilterChain;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.filter.ForwardedHeaderFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * TOK-02 bearer token auth. The service-level tests check {@link OrgAccessService} against a token
 * principal on the security context. The MockMvc tests send real {@code Authorization: Bearer ek_}
 * headers through the security chain.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class TOK02BearerAuthIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String TOKEN_ID = "01TOKENTOK02TESTTOKEN0001";
  private static final String AUTHORIZATION = HttpHeaders.AUTHORIZATION;
  private static final String SET_COOKIE = HttpHeaders.SET_COOKIE;
  private static final String PROJECT_RUNS = "/api/v1/projects/{id}/runs";
  private static final String RUN = "/api/v1/runs/{runId}";
  private static final String STREAM = "/api/v1/runs/{runId}/logs/stream";
  private static final String FORBIDDEN_BODY =
      "{\"type\":\"https://emitkit.dev/errors/FORBIDDEN\",\"title\":\"Forbidden\","
          + "\"status\":403,\"detail\":\"Access denied.\",\"code\":\"FORBIDDEN\"}";
  private static final String MISSING_ID = "01MISSINGRUN0000000000000A";
  private static final String TRIGGER_BODY = "{\"dryRun\":false}";
  private static final String INTERNAL_BODY =
      "{\"type\":\"https://emitkit.dev/errors/INTERNAL\",\"title\":\"Internal Server Error\","
          + "\"status\":500,\"detail\":\"An unexpected error occurred.\",\"code\":\"INTERNAL\"}";
  private static final String UNAUTHENTICATED_BODY =
      "{\"type\":\"https://emitkit.dev/errors/UNAUTHENTICATED\",\"title\":\"Unauthorized\","
          + "\"status\":401,\"detail\":\"Authentication is required.\",\"code\":\"UNAUTHENTICATED\"}";
  private static final Instant BASE = Instant.parse("2026-03-01T10:00:00Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String SPEC_PATH = "openapi.yaml";
  private static final String SPEC =
      """
      openapi: 3.1.0
      info:
        title: Pets
        version: 1.2.3
      paths: {}
      """;
  private static final String EDITED =
      """
      openapi: 3.1.0
      info:
        title: Pets
        version: 1.3.0
      paths: {}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private OrgAccessService orgAccess;
  @Autowired private FlagSwitch flags;
  @Autowired private OrganizationRepository organizations;
  @Autowired private UserRepository users;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository generationRuns;
  @Autowired private GenerationRunLogRepository logs;
  @Autowired private OAuthAccountRepository oauth;
  @Autowired private ProjectPublishTargetRepository publishTargets;
  @MockitoSpyBean private ApiTokenRepository tokens;
  @MockitoSpyBean private TokenRateLimiter rateLimiter;
  @MockitoBean private VcsProvider vcsProvider;
  @MockitoBean private RabbitTemplate rabbit;
  @Autowired private RunService runs;
  @Autowired private SpecSourceRepository specSources;
  private InMemoryVcsClient vcs;
  @Autowired private StringRedisTemplate redis;

  @SuppressWarnings({"rawtypes", "unchecked"})
  @Autowired
  private SessionRepository sessions;

  @Autowired private JdbcClient jdbc;

  @BeforeEach
  void resetData() {
    flags.resetAll();
    flags.set(FeatureFlag.API_TOKENS, true);
    logs.deleteAllInBatch();
    generationRuns.deleteAllInBatch();
    configs.deleteAll();
    projects.deleteAll();
    tokens.deleteAll();
    orgMembers.deleteAll();
    organizations.deleteAll();
    oauth.deleteAll();
    users.deleteAll();
    vcs = new InMemoryVcsClient();
    when(vcsProvider.forProject(anyString())).thenReturn(vcs);
  }

  @AfterEach
  void clearSecurityContext() {
    TestSecurityContextHolder.clearContext();
  }

  // ---- OrgAccessService on a token principal -------------------------------------------------

  @Test
  void tokenForOwnOrg_requireGrantedPermission_returnsMembershipWithNullUser() {
    Organization acme = org("acme");
    signIn(token(acme.getId(), TokenScope.RUNS_READ));

    Membership membership = orgAccess.require(acme.getId(), Permission.RUN_VIEW);

    assertThat(membership.orgId()).isEqualTo(acme.getId());
    assertThat(membership.userId()).isNull();
    assertThat(membership.role()).isNull();
  }

  @Test
  void tokenForOtherOrg_returns404() {
    Organization acme = org("acme");
    Organization beta = org("beta");
    signIn(token(acme.getId(), TokenScope.RUNS_READ));

    AppException thrown =
        catchThrowableOfType(
            () -> orgAccess.require(beta.getId(), Permission.RUN_VIEW), AppException.class);

    assertThat(thrown.code()).isEqualTo(ErrorCode.NOT_FOUND);
    assertThat(thrown.getMessage()).isEqualTo("organization not found");
  }

  @Test
  void missingScope_returns403() {
    Organization acme = org("acme");
    signIn(token(acme.getId(), TokenScope.RUNS_READ));

    AppException thrown =
        catchThrowableOfType(
            () -> orgAccess.require(acme.getId(), Permission.RUN_TRIGGER), AppException.class);

    assertThat(thrown.code()).isEqualTo(ErrorCode.FORBIDDEN);
    assertThat(thrown.getMessage()).isEqualTo("token scope does not allow RUN_TRIGGER");
  }

  @Test
  void tokenWithEveryScope_stillCannotReachOrgView() {
    Organization acme = org("acme");
    signIn(token(acme.getId(), TokenScope.values()));

    AppException thrown =
        catchThrowableOfType(
            () -> orgAccess.require(acme.getId(), Permission.ORG_VIEW), AppException.class);

    assertThat(thrown.code()).isEqualTo(ErrorCode.FORBIDDEN);
  }

  // ---- OrgAccessService.currentUserIdOrNull() ------------------------------------------------

  @Test
  void currentUserIdOrNull_tokenGivesNull() {
    Organization acme = org("acme");
    signIn(token(acme.getId(), TokenScope.RUNS_READ));

    assertThat(OrgAccessService.currentUserIdOrNull()).isNull();
  }

  @Test
  void currentUserIdOrNull_sessionUserGivesTheUserId() {
    TestSecurityContextHolder.setAuthentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser("01SESSIONUSER000000000000A", "octo"), List.of(), "github"));

    assertThat(OrgAccessService.currentUserIdOrNull()).isEqualTo("01SESSIONUSER000000000000A");
  }

  @Test
  void currentUserIdOrNull_withoutAuthentication_throwsIllegalState() {
    TestSecurityContextHolder.clearContext();

    assertThatThrownBy(() -> OrgAccessService.currentUserIdOrNull())
        .isInstanceOf(IllegalStateException.class);
  }

  // ---- run start, spec save and the audit actor ----------------------------------------------

  @Test
  void tokenWithRunsTrigger_startsRunWithNullTriggeredBy() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:trigger");

    String runId = startRunId(startRunAs(acme, token.header()));

    assertThat(generationRuns.findById(runId).orElseThrow().getTriggeredByUserId()).isNull();
    assertJobQueued(runId);
  }

  @Test
  void tokenWithoutRunsTrigger_startingRun_returns403() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read", "specs:read");

    startRunAs(acme, token.header())
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow RUN_TRIGGER"));

    assertThat(runIds()).containsOnly(acme.run().getId());
  }

  @Test
  void sessionUser_startingRun_recordsTheirUserIdAndAuditsAsUser() throws Exception {
    Tenant acme = tenant("acme", 1);

    String runId = startRunId(startRunAs(acme, signedInAs(acme.owner())));

    assertThat(generationRuns.findById(runId).orElseThrow().getTriggeredByUserId())
        .isEqualTo(acme.owner().getId());
    assertThat(auditRow("run.trigger", runId))
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", acme.owner().getId());
  }

  @Test
  void auditActorIsToken_forRunStartedWithToken() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:trigger");

    String runId = startRunId(startRunAs(acme, token.header()));

    assertThat(auditRow("run.trigger", runId))
        .containsEntry("actor_type", "TOKEN")
        .containsEntry("actor_id", token.id());
  }

  @Test
  void auditActorContext_isClosedAfterTokenRequest() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:trigger");
    startRunAs(acme, token.header()).andExpect(status().isCreated());

    // MockMvc ran the token request on this thread. A direct call with no request and no security
    // context must not inherit the token actor.
    TestSecurityContextHolder.clearContext();
    SpecSource source = specSources.findDefault(acme.project().getId()).orElseThrow();
    GenerationRun direct = runs.create(source, MANUAL, false, null, null);

    assertThat(auditRow("run.trigger", direct.getId()))
        .containsEntry("actor_type", "SYSTEM")
        .containsEntry("actor_id", null);
  }

  @Test
  void tokenCannotReachUserOnlyEndpoints() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, everyScope());

    mvc.perform(get("/api/v1/me").header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(content().string(FORBIDDEN_BODY));
  }

  @Test
  void tokenCannotManageTokens() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, everyScope());

    mvc.perform(
            post("/api/v1/orgs/{orgId}/tokens", acme.org().getId())
                .header(AUTHORIZATION, token.header())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden())
        .andExpect(content().string(FORBIDDEN_BODY));
    mvc.perform(delete("/api/v1/tokens/{tid}", token.id()).header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(content().string(FORBIDDEN_BODY));

    assertThat(tokens.findById(token.id()).orElseThrow().getRevokedAt()).isNull();
  }

  @Test
  void tokenWithEveryScope_runActionsNeedTheirPermission_notA500() throws Exception {
    // Each action reads the user only after its permission check, so a token gets a 403 and no
    // NullPointerException from user.userId().
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, everyScope());
    String runId = acme.run().getId();

    mvc.perform(post("/api/v1/runs/{runId}/cancel", runId).header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow RUN_CANCEL"));
    mvc.perform(post("/api/v1/runs/{runId}/rerun", runId).header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow RUN_RERUN"));
    mvc.perform(
            post("/api/v1/runs/{runId}/approval", runId)
                .header(AUTHORIZATION, token.header())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"APPROVED\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow RUN_APPROVE"));
  }

  @Test
  void tokenWithEveryScope_configSave_notA500() throws Exception {
    // ConfigService reads the signed-in user only after CONFIG_EDIT is checked.
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, everyScope());

    mvc.perform(
            put("/api/v1/projects/{id}/config", acme.project().getId())
                .header(AUTHORIZATION, token.header())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"outputs\":[\"SDK\"],\"outputDir\":\".emitkit/\","
                        + "\"versionStrategy\":\"EMITKIT_MANAGED\",\"breakingGate\":\"ALLOW\","
                        + "\"lintFailOn\":\"NEVER\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow CONFIG_EDIT"));
  }

  @Test
  void specWriteWithSpecsWriteToken_doesNotNpe() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "specs:write");
    seedSpecFile(acme);

    String body =
        saveSpec(acme, token.header(), EDITED, false)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.runId").value(nullValue()))
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(vcs.file(repo(acme), SPEC_PATH).content()).isEqualTo(EDITED);
    assertThat(JsonPath.<String>read(body, "$.newSha")).isEqualTo(GitBlob.sha(EDITED));
    assertThat(auditRow("spec.update", acme.project().getId()))
        .containsEntry("actor_type", "TOKEN")
        .containsEntry("actor_id", token.id());
  }

  @Test
  void specWriteWithGenerate_needsRunsTrigger() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded specsOnly = seedToken(acme, "specs:write");
    seedSpecFile(acme);

    saveSpec(acme, specsOnly.header(), EDITED, true)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow RUN_TRIGGER"));
    assertThat(vcs.file(repo(acme), SPEC_PATH).content()).isEqualTo(SPEC);
    assertThat(runIds()).containsOnly(acme.run().getId());

    Seeded withTrigger = seedToken(acme, "specs:write", "runs:trigger");
    String body =
        saveSpec(acme, withTrigger.header(), EDITED, true)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.runError").value(nullValue()))
            .andReturn()
            .getResponse()
            .getContentAsString();

    String runId = JsonPath.read(body, "$.runId");
    assertThat(generationRuns.findById(runId).orElseThrow().getTriggeredByUserId()).isNull();
    assertThat(vcs.file(repo(acme), SPEC_PATH).content()).isEqualTo(EDITED);
    assertThat(auditRow("spec.update", acme.project().getId()))
        .containsEntry("actor_type", "TOKEN")
        .containsEntry("actor_id", withTrigger.id());
  }

  @Test
  void sessionUser_savingSpecWithGenerate_recordsTheirUserId() throws Exception {
    Tenant acme = tenant("acme", 1);
    seedSpecFile(acme);

    String body =
        saveSpec(acme, signedInAs(acme.owner()), EDITED, true)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    String runId = JsonPath.read(body, "$.runId");
    assertThat(generationRuns.findById(runId).orElseThrow().getTriggeredByUserId())
        .isEqualTo(acme.owner().getId());
    assertThat(auditRow("run.trigger", runId))
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", acme.owner().getId());
  }

  // ---- the bearer filter, through MockMvc ----------------------------------------------------

  @Test
  void tokenForOtherOrg_projectAndRunRoutes_return404() throws Exception {
    Tenant acme = tenant("acme", 1);
    Tenant beta = tenant("beta", 2);
    Seeded acmeToken = seedToken(acme, "runs:read");

    String missingProject =
        mvc.perform(get(PROJECT_RUNS, MISSING_ID).header(AUTHORIZATION, acmeToken.header()))
            .andExpect(status().isNotFound())
            .andReturn()
            .getResponse()
            .getContentAsString();
    MvcResult crossProject =
        mvc.perform(
                get(PROJECT_RUNS, beta.project().getId()).header(AUTHORIZATION, acmeToken.header()))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.detail").value("project not found"))
            .andReturn();
    assertThat(withoutInstance(body(crossProject))).isEqualTo(withoutInstance(missingProject));

    String missingRun =
        mvc.perform(get(RUN, MISSING_ID).header(AUTHORIZATION, acmeToken.header()))
            .andExpect(status().isNotFound())
            .andReturn()
            .getResponse()
            .getContentAsString();
    MvcResult crossRun =
        mvc.perform(get(RUN, beta.run().getId()).header(AUTHORIZATION, acmeToken.header()))
            .andExpect(status().isNotFound())
            .andReturn();
    assertThat(withoutInstance(body(crossRun))).isEqualTo(withoutInstance(missingRun));
  }

  @Test
  void validToken_authenticatesAsTokenPrincipal() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");

    mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, token.header()))
        .andExpect(status().isOk());
  }

  @Test
  void bearerTokenRequest_skipsCsrf() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");

    // runs:read cannot trigger a run, so the answer is the permission 403, not the CSRF "Access
    // denied." body. Task 4 makes the runs:trigger POST succeed.
    mvc.perform(
            post(PROJECT_RUNS, acme.project().getId())
                .header(AUTHORIZATION, token.header())
                .contentType(MediaType.APPLICATION_JSON)
                .content(TRIGGER_BODY))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow RUN_TRIGGER"));
  }

  @Test
  void tokenRequest_createsNoSession() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    Set<String> sessionKeysBefore = sessionKeys();

    MvcResult result =
        mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, token.header()))
            .andExpect(status().isOk())
            .andReturn();

    assertThat(sessionCookies(result)).isEmpty();
    assertThat(sessionKeys()).isEqualTo(sessionKeysBefore);
  }

  /**
   * The control for the test above: a session written through Spring Session shows up in the key
   * check, so an unchanged key set after a token request means no session was stored. MockMvc does
   * not commit the OAuth start's session, so the control writes one directly.
   */
  @Test
  void sessionKeyCheck_seesASessionWrittenThroughSpringSession() {
    Set<String> sessionKeysBefore = sessionKeys();

    Session session = sessions.createSession();
    sessions.save(session);

    assertThat(sessionKeys()).isNotEqualTo(sessionKeysBefore);
  }

  @Test
  void wrongSecret_returns401() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");

    mvc.perform(
            get(PROJECT_RUNS, acme.project().getId())
                .header(AUTHORIZATION, flipLastChar(token.header())))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void malformedToken_returns401() throws Exception {
    Tenant acme = tenant("acme", 1);

    mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, "Bearer ek_short"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void unknownPrefix_returns401() throws Exception {
    Tenant acme = tenant("acme", 1);

    mvc.perform(
            get(PROJECT_RUNS, acme.project().getId())
                .header(AUTHORIZATION, "Bearer ek_ZZZZZZZZ_" + "A".repeat(32)))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void revokedToken_returns401() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    revoke(token.id());

    mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, token.header()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void expiredToken_returns401() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = saveToken(acme, Instant.parse("2020-01-01T00:00:00Z"), "runs:read");

    mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, token.header()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void nonEkBearer_isIgnored_andSessionRulesApply() throws Exception {
    Tenant acme = tenant("acme", 1);
    clearInvocations(tokens);

    mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, "Bearer foo"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().string(UNAUTHENTICATED_BODY));
    verify(tokens, never()).findByPrefix(anyString());
  }

  @Test
  void unknownStoredScope_isIgnored_notA500() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = saveToken(acme, null, "runs:read", "legacy:x");

    mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, token.header()))
        .andExpect(status().isOk());
    // Only runs:read survived, so the trigger is still refused by permission.
    mvc.perform(
            post(PROJECT_RUNS, acme.project().getId())
                .header(AUTHORIZATION, token.header())
                .contentType(MediaType.APPLICATION_JSON)
                .content(TRIGGER_BODY))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow RUN_TRIGGER"));
  }

  @Test
  void tokenFlagOff_returns404() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    flags.set(FeatureFlag.API_TOKENS, false);

    // The filter answers, so the controller's own "project not found" never appears.
    mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, token.header()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("Not found."));
  }

  @Test
  void tokenFlagOnForOtherOrgOnly_returns404() throws Exception {
    Tenant acme = tenant("acme", 1);
    Tenant beta = tenant("beta", 2);
    Seeded acmeToken = seedToken(acme, "runs:read");
    Seeded betaToken = seedToken(beta, "runs:read");
    flags.allowOrgs(FeatureFlag.API_TOKENS, beta.org().getId());

    mvc.perform(get(PROJECT_RUNS, acme.project().getId()).header(AUTHORIZATION, acmeToken.header()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("Not found."));
    mvc.perform(get(PROJECT_RUNS, beta.project().getId()).header(AUTHORIZATION, betaToken.header()))
        .andExpect(status().isOk());
  }

  @Test
  void invalidBearer_doesNotFallBackToSession() throws Exception {
    // The session user is an admin of the project's org, so a fallback to it would answer 200.
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");

    mvc.perform(
            get(PROJECT_RUNS, acme.project().getId())
                .with(signedInAs(acme.owner()))
                .header(AUTHORIZATION, flipLastChar(token.header())))
        .andExpect(status().isUnauthorized())
        .andExpect(content().string(UNAUTHENTICATED_BODY));
  }

  @Test
  void validBearer_withSessionCookie_actsAsTokenNotUser() throws Exception {
    // The session is an admin of beta; the token is for acme. The token context replaces the
    // session, so beta's project is not visible to the request.
    Tenant acme = tenant("acme", 1);
    Tenant beta = tenant("beta", 2);
    Seeded acmeToken = seedToken(acme, "runs:read");

    mvc.perform(
            get(PROJECT_RUNS, beta.project().getId())
                .with(signedInAs(beta.owner()))
                .header(AUTHORIZATION, acmeToken.header()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("project not found"));
  }

  @Test
  void sessionRequest_withoutBearer_stillNeedsCsrf() throws Exception {
    Tenant acme = tenant("acme", 1);

    mvc.perform(
            post(PROJECT_RUNS, acme.project().getId())
                .with(signedInAs(acme.owner()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(TRIGGER_BODY))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("Access denied."));
  }

  @Test
  void tokenOutsideAllowlist_returns403() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read", "specs:write");
    String orgId = acme.org().getId();

    mvc.perform(get("/api/v1/orgs/{orgId}/projects", orgId).header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(content().string(FORBIDDEN_BODY));
    mvc.perform(get("/api/v1/me").header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(content().string(FORBIDDEN_BODY));
    mvc.perform(get("/api/v1/orgs/{orgId}/tokens", orgId).header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(content().string(FORBIDDEN_BODY));
    mvc.perform(post("/api/v1/lint").header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(content().string(FORBIDDEN_BODY));
  }

  @Test
  void errorBodies_doNotRevealWhichCheckFailed() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded valid = seedToken(acme, "runs:read");
    Seeded revoked = seedToken(acme, "runs:read");
    revoke(revoked.id());
    Seeded expired = saveToken(acme, Instant.parse("2020-01-01T00:00:00Z"), "runs:read");
    String projectId = acme.project().getId();

    // A valid session is attached to every request, so a 401 can only be the filter's answer.
    List<String> bodies = new ArrayList<>();
    bodies.add(bodyOfRejected(acme, projectId, flipLastChar(valid.header())));
    bodies.add(bodyOfRejected(acme, projectId, "Bearer ek_ZZZZZZZZ_" + "A".repeat(32)));
    bodies.add(bodyOfRejected(acme, projectId, revoked.header()));
    bodies.add(bodyOfRejected(acme, projectId, expired.header()));

    assertThat(bodies).containsOnly(UNAUTHENTICATED_BODY);
  }

  // ---- last_used_at and the per-token rate limit ---------------------------------------------

  @Test
  void lastUsedAt_updatedAtMostOncePerMinute() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    String projectId = acme.project().getId();

    runsRequest(projectId, token).andExpect(status().isOk());
    Instant first = lastUsed(token.id());
    assertThat(first).isNotNull();

    runsRequest(projectId, token).andExpect(status().isOk());
    assertThat(lastUsed(token.id())).isEqualTo(first);

    // Age the stored value past the one-minute window; the next request writes again.
    setLastUsed(token.id(), Instant.now().minusSeconds(61));
    runsRequest(projectId, token).andExpect(status().isOk());
    assertThat(lastUsed(token.id())).isAfter(Instant.now().minusSeconds(30));

    // A value 30 s old is inside the window, so the next request leaves it unchanged.
    Instant thirtySecondsAgo = Instant.now().minusSeconds(30).truncatedTo(ChronoUnit.MILLIS);
    setLastUsed(token.id(), thirtySecondsAgo);
    runsRequest(projectId, token).andExpect(status().isOk());
    assertThat(lastUsed(token.id())).isEqualTo(thirtySecondsAgo);
  }

  @Test
  void sixtyRequestsInAMinute_areAllServed() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");

    for (int i = 0; i < 60; i++) {
      runsRequest(acme.project().getId(), token).andExpect(status().isOk());
    }
  }

  /**
   * The bucket is drained through the limiter, not by sixty slow requests, because the bucket
   * refills a token a second and slow requests could refill one before the 61st.
   */
  @Test
  void sixtyFirstRequestInAMinute_returns429WithRetryAfter() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    drain(token.id());

    MvcResult limited =
        runsRequest(acme.project().getId(), token)
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
            .andReturn();

    long retryAfter = Long.parseLong(limited.getResponse().getHeader(HttpHeaders.RETRY_AFTER));
    assertThat(retryAfter).isBetween(1L, 60L);
  }

  @Test
  void rateLimit_isPerToken() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded exhausted = seedToken(acme, "runs:read");
    Seeded other = seedToken(acme, "runs:read");
    drain(exhausted.id());

    runsRequest(acme.project().getId(), exhausted).andExpect(status().isTooManyRequests());
    runsRequest(acme.project().getId(), other).andExpect(status().isOk());
  }

  @Test
  void rateLimitedRequest_doesNotWriteLastUsedAt() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    drain(token.id());

    runsRequest(acme.project().getId(), token).andExpect(status().isTooManyRequests());

    assertThat(lastUsed(token.id())).isNull();
  }

  /**
   * A plain request takes exactly one token: the limiter is consulted once for it. The SSE stream
   * is a second dispatch of the same request, so its async dispatch consults the limiter again only
   * if it is wrong. The token is looked up on both dispatches (R10), and last_used_at is written
   * once, on the first.
   */
  @Test
  void filterRunsOncePerRequest_plainRequest_takesOneToken() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    clearInvocations(rateLimiter);

    runsRequest(acme.project().getId(), token).andExpect(status().isOk());

    verify(rateLimiter, times(1)).tryConsume(token.id());
  }

  @Test
  void filterRunsOncePerRequest_sseStream_takesOneTokenAcrossItsAsyncDispatch() throws Exception {
    Tenant acme = tenant("acme", 1);
    storeLogs(acme.run().getId(), 1, 3);
    Seeded token = seedToken(acme, "runs:read");
    clearInvocations(rateLimiter, tokens);

    MvcResult stream =
        mvc.perform(
                get(STREAM, acme.run().getId())
                    .header(AUTHORIZATION, token.header())
                    .accept(MediaType.TEXT_EVENT_STREAM))
            .andExpect(request().asyncStarted())
            .andReturn();
    await(() -> body(stream).contains("event:done"));
    assertCompleted(stream);
    mvc.perform(asyncDispatch(stream)).andExpect(status().isOk());

    verify(rateLimiter, times(1)).tryConsume(token.id());
    verify(tokens, times(2)).findByPrefix(anyString());
    verify(tokens, times(1)).touchLastUsed(eq(token.id()), any(), any());
  }

  // ---- a token with every scope still needs the permission for these routes -----------------

  private static final String SPEC_SOURCE_BODY =
      "{\"name\":\"Extra\",\"slug\":\"extra\",\"kind\":\"REPO_FILE\",\"specPath\":\"x.yaml\"}";

  @Test
  void everyScopeToken_deleteProject_isForbiddenAndDeletesNothing() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, everyScope());
    String projectId = acme.project().getId();

    mvc.perform(delete("/api/v1/projects/{id}", projectId).header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow PROJECT_DELETE"));
    assertThat(projects.findById(projectId)).isPresent();
  }

  @Test
  void everyScopeToken_registerWebhook_isForbiddenAndRegistersNothing() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, everyScope());
    String projectId = acme.project().getId();

    mvc.perform(
            post("/api/v1/projects/{id}/webhook", projectId).header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow CONFIG_EDIT"));
    assertThat(projects.findById(projectId).orElseThrow().getWebhookId()).isNull();
  }

  @Test
  void everyScopeToken_createSpecSource_isForbiddenAndCreatesNothing() throws Exception {
    flags.set(FeatureFlag.MULTI_SPEC, true);
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, everyScope());
    String projectId = acme.project().getId();
    int sourcesBefore = specSources.findByProjectIdOrderByCreatedAtAscIdAsc(projectId).size();

    mvc.perform(
            post("/api/v1/projects/{id}/spec-sources", projectId)
                .header(AUTHORIZATION, token.header())
                .contentType(MediaType.APPLICATION_JSON)
                .content(SPEC_SOURCE_BODY))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow CONFIG_EDIT"));
    assertThat(specSources.findByProjectIdOrderByCreatedAtAscIdAsc(projectId))
        .hasSize(sourcesBefore);
  }

  @Test
  void everyScopeToken_replacePublishTargets_isForbiddenAndWritesNothing() throws Exception {
    flags.set(FeatureFlag.DIRECT_PUBLISH, true);
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, everyScope());
    String projectId = acme.project().getId();

    mvc.perform(
            put("/api/v1/projects/{id}/publish-targets", projectId)
                .header(AUTHORIZATION, token.header())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"targets\":[]}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("token scope does not allow CONFIG_EDIT"));
    assertThat(publishTargets.findByProjectId(projectId)).isEmpty();
  }

  /**
   * The filter alone, on a plain request, so the session check does not depend on MockMvc state.
   * The csrf() test helper swaps a session-backed token repository into the shared CsrfFilter and
   * never restores it, so a later MockMvc request can get a session that production would not
   * create.
   */
  @Test
  void bearerFilter_tokenRequest_createsNoHttpSession() throws Exception {
    String orgId = "01FORWARDEDORG000000000000";
    TokenAuthenticator authenticator = mock(TokenAuthenticator.class);
    when(authenticator.authenticate(anyString()))
        .thenReturn(Optional.of(new TokenPrincipal(TOKEN_ID, orgId, Set.of(TokenScope.RUNS_READ))));
    FeatureFlags featureFlags = mock(FeatureFlags.class);
    when(featureFlags.isEnabled(FeatureFlag.API_TOKENS, orgId)).thenReturn(true);
    BearerTokenFilter bearer =
        new BearerTokenFilter(authenticator, featureFlags, mock(TokenRateLimiter.class));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/projects/p/runs");
    request.addHeader(AUTHORIZATION, "Bearer ek_nosession");
    FilterChain downstream = mock(FilterChain.class);

    bearer.doFilter(request, new MockHttpServletResponse(), downstream);

    verify(downstream).doFilter(any(), any());
    assertThat(request.getSession(false)).isNull();
  }

  // ---- failures on the token path -----------------------------------------------------------

  /** A failed last_used_at write is logged and the request still succeeds. */
  @Test
  void lastUsedWriteFails_requestStillSucceeds() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    doThrow(new DataAccessResourceFailureException("database unavailable"))
        .when(tokens)
        .touchLastUsed(anyString(), any(), any());

    List<ILoggingEvent> logs =
        LimiterTestSupport.capture(
            BearerTokenFilter.class,
            () -> runsRequest(acme.project().getId(), token).andExpect(status().isOk()));

    assertThat(logs)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.WARN);
          assertThat(event.getFormattedMessage())
              .contains(token.id())
              .doesNotContain(plaintext(token));
        });
  }

  /**
   * A failure while authenticating answers 500 with the INTERNAL body, which carries no detail, and
   * logs an ERROR with no token material. The chain does not run.
   */
  @Test
  void authenticationFails_answers500WithoutDetail_andLogsAnError() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");
    doThrow(new IllegalStateException("connection pool exhausted"))
        .when(tokens)
        .findByPrefix(anyString());

    List<ILoggingEvent> logs =
        LimiterTestSupport.capture(
            BearerTokenFilter.class,
            () ->
                runsRequest(acme.project().getId(), token)
                    .andExpect(status().isInternalServerError())
                    .andExpect(content().string(INTERNAL_BODY)));

    assertThat(logs)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.ERROR);
          assertThat(event.getFormattedMessage())
              .doesNotContain(plaintext(token))
              .doesNotContain(prefixOf(token));
          assertThat(event.getThrowableProxy().getMessage())
              .doesNotContain(plaintext(token))
              .doesNotContain(prefixOf(token));
        });
  }

  @Test
  void sseLogStream_withToken_completes() throws Exception {
    Tenant acme = tenant("acme", 1);
    storeLogs(acme.run().getId(), 1, 3);
    Seeded token = seedToken(acme, "runs:read");

    MvcResult stream =
        mvc.perform(
                get(STREAM, acme.run().getId())
                    .header(AUTHORIZATION, token.header())
                    .accept(MediaType.TEXT_EVENT_STREAM))
            .andExpect(request().asyncStarted())
            .andReturn();
    await(() -> body(stream).contains("event:done"));
    assertCompleted(stream);

    // The async dispatch runs through the chain again and is not rejected.
    mvc.perform(asyncDispatch(stream)).andExpect(status().isOk());
    assertThat(body(stream)).contains("event:done").doesNotContain("UNAUTHENTICATED");
  }

  /** R10: a token revoked before the async dispatch does not write into or continue the stream. */
  @Test
  void tokenRevokedMidStream_asyncDispatchWritesNothing() throws Exception {
    Tenant acme = tenant("acme", 1);
    storeLogs(acme.run().getId(), 1, 3);
    Seeded token = seedToken(acme, "runs:read");

    MvcResult stream =
        mvc.perform(
                get(STREAM, acme.run().getId())
                    .header(AUTHORIZATION, token.header())
                    .accept(MediaType.TEXT_EVENT_STREAM))
            .andExpect(request().asyncStarted())
            .andReturn();
    await(() -> body(stream).contains("event:done"));
    assertCompleted(stream);
    String before = body(stream);

    revoke(token.id());
    mvc.perform(asyncDispatch(stream)).andExpect(status().isOk());

    assertThat(body(stream)).isEqualTo(before).doesNotContain("UNAUTHENTICATED");
  }

  @Test
  void tokenRequest_cannotReachLogout() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");

    // A valid token on the logout route is outside the allowlist: 403, and no logout happens.
    MvcResult valid =
        mvc.perform(
                post("/api/v1/logout")
                    .with(signedInAs(acme.owner()))
                    .header(AUTHORIZATION, token.header()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.detail").value("Access denied."))
            .andReturn();
    assertThat(sessionCookies(valid)).isEmpty();

    // A junk Bearer ek_ value is rejected before LogoutFilter, so the session cannot be ended.
    MvcResult junk =
        mvc.perform(
                post("/api/v1/logout")
                    .with(signedInAs(acme.owner()))
                    .header(AUTHORIZATION, "Bearer ek_short"))
            .andExpect(status().isUnauthorized())
            .andExpect(content().string(UNAUTHENTICATED_BODY))
            .andReturn();
    assertThat(sessionCookies(junk)).isEmpty();
  }

  /**
   * R17: the allowlist matches the path inside the application. A client-sent X-Forwarded-Prefix
   * (ForwardedHeaderFilter, in production) is part of the raw request URI but not of the path that
   * routing uses, so it must not open a route.
   */
  @Test
  void tokenRequest_forwardedPrefixCannotReachOutsideTheAllowlist() throws Exception {
    Tenant acme = tenant("acme", 1);
    Seeded token = seedToken(acme, "runs:read");

    mvc.perform(
            get("/api/v1/projects/api/v1/me")
                .contextPath("/api/v1/projects")
                .header(AUTHORIZATION, token.header()))
        .andExpect(status().isForbidden())
        .andExpect(content().string(FORBIDDEN_BODY));
  }

  @Test
  void forwardedPrefix_throughForwardedHeaderFilter_cannotReachOutsideTheAllowlist()
      throws Exception {
    for (String[] route :
        List.of(
            new String[] {"GET", "/api/v1/me"},
            new String[] {"POST", "/api/v1/logout"},
            new String[] {"GET", "/api/v1/orgs/01ORG/projects"})) {
      MockHttpServletResponse response =
          throughForwardingAndBearer(
              route[0], route[1], "/api/v1/projects", mock(FilterChain.class));

      assertThat(response.getStatus()).as(route[1]).isEqualTo(403);
      assertThat(response.getContentAsString()).as(route[1]).isEqualTo(FORBIDDEN_BODY);
    }
  }

  @Test
  void allowedRoute_withHarmlessForwardedPrefix_passesTheAllowlist() throws Exception {
    FilterChain downstream = mock(FilterChain.class);

    MockHttpServletResponse response =
        throughForwardingAndBearer("GET", "/api/v1/runs/01RUN", "/gateway", downstream);

    verify(downstream).doFilter(any(), any());
    assertThat(response.getStatus()).isEqualTo(200);
  }

  /**
   * Runs one request through ForwardedHeaderFilter and then BearerTokenFilter, as production does.
   * The authenticator accepts any token and the org has the flag on; no Spring context is needed.
   */
  private static MockHttpServletResponse throughForwardingAndBearer(
      String method, String uri, String forwardedPrefix, FilterChain downstream) throws Exception {
    String orgId = "01FORWARDEDORG000000000000";
    TokenAuthenticator authenticator = mock(TokenAuthenticator.class);
    when(authenticator.authenticate(anyString()))
        .thenReturn(Optional.of(new TokenPrincipal(TOKEN_ID, orgId, Set.of(TokenScope.RUNS_READ))));
    FeatureFlags featureFlags = mock(FeatureFlags.class);
    when(featureFlags.isEnabled(FeatureFlag.API_TOKENS, orgId)).thenReturn(true);
    TokenRateLimiter rateLimiter = mock(TokenRateLimiter.class);
    BearerTokenFilter bearer = new BearerTokenFilter(authenticator, featureFlags, rateLimiter);

    MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
    request.addHeader(AUTHORIZATION, "Bearer ek_forwarded");
    request.addHeader("X-Forwarded-Prefix", forwardedPrefix);
    MockHttpServletResponse response = new MockHttpServletResponse();
    new ForwardedHeaderFilter()
        .doFilter(request, response, (req, res) -> bearer.doFilter(req, res, downstream));
    return response;
  }

  // ---- helpers -------------------------------------------------------------------------------

  /** Every scope's wire name, so a token can reach any route the scopes could grant. */
  private static String[] everyScope() {
    return Arrays.stream(TokenScope.values()).map(TokenScope::wireName).toArray(String[]::new);
  }

  private static String repo(Tenant tenant) {
    return tenant.project().getRepoFullName();
  }

  /** Creates the tenant's repository with the spec file the project points at. */
  private void seedSpecFile(Tenant tenant) {
    String repo = repo(tenant);
    String owner = repo.substring(0, repo.indexOf('/'));
    vcs.createRepo(owner, repo.substring(owner.length() + 1), false);
    vcs.putFile(repo, SPEC_PATH, SPEC, null, "add spec", "main");
  }

  /** A POST that starts a run of the tenant's project, with the given authentication. */
  private ResultActions startRunAs(Tenant tenant, String authorization) throws Exception {
    return mvc.perform(
        post(PROJECT_RUNS, tenant.project().getId())
            .header(AUTHORIZATION, authorization)
            .contentType(MediaType.APPLICATION_JSON)
            .content(TRIGGER_BODY));
  }

  private ResultActions startRunAs(Tenant tenant, RequestPostProcessor signedIn) throws Exception {
    return mvc.perform(
        post(PROJECT_RUNS, tenant.project().getId())
            .with(csrf())
            .with(signedIn)
            .contentType(MediaType.APPLICATION_JSON)
            .content(TRIGGER_BODY));
  }

  private static String startRunId(ResultActions started) throws Exception {
    String body =
        started.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return JsonPath.read(body, "$.id");
  }

  /** A PUT of the spec with the base sha, which is the sha of the seeded file. */
  private ResultActions saveSpec(Tenant tenant, String authorization, String content, boolean gen)
      throws Exception {
    return mvc.perform(specPut(tenant, content, gen).header(AUTHORIZATION, authorization));
  }

  private ResultActions saveSpec(
      Tenant tenant, RequestPostProcessor signedIn, String content, boolean gen) throws Exception {
    return mvc.perform(specPut(tenant, content, gen).with(csrf()).with(signedIn));
  }

  private MockHttpServletRequestBuilder specPut(Tenant tenant, String content, boolean generate) {
    String body =
        JSON.writeValueAsString(new SaveSpecRequest(content, GitBlob.sha(SPEC), null, generate));
    return put("/api/v1/projects/{id}/spec", tenant.project().getId())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  /** The audit row of an action on one target; each test's ids are fresh, so there is one. */
  private Map<String, Object> auditRow(String action, String targetId) {
    return jdbc.sql(
            "select actor_type, actor_id from audit_events where action = :action"
                + " and target_id = :target")
        .param("action", action)
        .param("target", targetId)
        .query()
        .singleRow();
  }

  /** The ids of every run row; a tenant starts with its one seeded run. */
  private List<String> runIds() {
    return generationRuns.findAll().stream().map(GenerationRun::getId).toList();
  }

  /** The run's job was handed to the broker once, for the run's spec source. */
  private void assertJobQueued(String runId) {
    String specSourceId = generationRuns.findById(runId).orElseThrow().getSpecSourceId();
    verify(rabbit)
        .convertAndSend(
            eq(Queues.JOBS_EXCHANGE),
            eq(Queues.JOBS_ROUTING_KEY),
            eq(new GenerationJob(runId, 0, specSourceId)));
  }

  /** A token row and the header that carries its plaintext. */
  private record Seeded(String id, String header) {}

  /** An org with one admin owner, one project and one finished run. */
  private record Tenant(Organization org, User owner, Project project, GenerationRun run) {}

  /** A GET of the project's runs with the token's header, whatever the response. */
  private ResultActions runsRequest(String projectId, Seeded token) throws Exception {
    return mvc.perform(get(PROJECT_RUNS, projectId).header(AUTHORIZATION, token.header()));
  }

  /** Takes the bucket's sixty tokens directly through the limiter; see the shared helper. */
  private void drain(String tokenId) {
    LimiterTestSupport.drainBucket(rateLimiter, tokenId);
  }

  private Instant lastUsed(String tokenId) {
    return tokens.findById(tokenId).orElseThrow().getLastUsedAt();
  }

  private void setLastUsed(String tokenId, Instant at) {
    jdbc.sql("update api_tokens set last_used_at = :at where id = :id")
        .param("at", Timestamp.from(at))
        .param("id", tokenId)
        .update();
  }

  /** The session keys in Redis; Spring Session stores them under the {@code emitkit} namespace. */
  private Set<String> sessionKeys() {
    return redis.keys("emitkit:*");
  }

  private Tenant tenant(String slug, long githubId) {
    Organization org =
        organizations.save(new Organization(null, null, "vcs-" + slug, slug, slug, false, null));
    User owner = user(githubId, slug + "-owner");
    orgMembers.save(new OrgMember(org.getId(), owner.getId(), ADMIN, RoleSource.SYNC));
    Project project =
        projects.save(
            new Project(
                null,
                org.getId(),
                slug + "/widgets",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                owner.getId()));
    ProjectConfig config =
        configs.save(
            new ProjectConfig(
                null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, owner.getId()));
    GenerationRun run =
        new GenerationRun(
            null, project.getId(), config.getId(), MANUAL, false, BASE.plusSeconds(1));
    run.setStatus(RunStatus.SUCCESS);
    run.setFinishedAt(BASE);
    return new Tenant(org, owner, project, generationRuns.saveAndFlush(run));
  }

  private User user(long githubId, String login) {
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/u/" + githubId));
  }

  private Seeded seedToken(Tenant tenant, String... scopes) {
    return saveToken(tenant, null, scopes);
  }

  /** Stores a token row for the tenant's org, with the plaintext the caller would send. */
  private Seeded saveToken(Tenant tenant, @Nullable Instant expiresAt, String... scopes) {
    TokenGenerator.GeneratedToken generated = TokenGenerator.generate();
    ApiToken row =
        tokens.save(
            new ApiToken(
                null,
                tenant.org().getId(),
                "ci",
                generated.hash(),
                generated.prefix(),
                List.of(scopes),
                tenant.owner().getId(),
                Instant.now(),
                expiresAt));
    return new Seeded(row.getId(), "Bearer " + generated.plaintext());
  }

  private void revoke(String tokenId) {
    ApiToken row = tokens.findById(tokenId).orElseThrow();
    row.revoke(Instant.now());
    tokens.saveAndFlush(row);
  }

  /** The header with its last secret character changed: the same prefix, a wrong secret. */
  private static String flipLastChar(String header) {
    char last = header.charAt(header.length() - 1);
    return header.substring(0, header.length() - 1) + (last == 'a' ? 'b' : 'a');
  }

  /** The body of a request that must be rejected with 401 for the given bearer header. */
  private String bodyOfRejected(Tenant tenant, String projectId, String header) throws Exception {
    return mvc.perform(
            get(PROJECT_RUNS, projectId)
                .with(signedInAs(tenant.owner()))
                .header(AUTHORIZATION, header))
        .andExpect(status().isUnauthorized())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  /** The plaintext token a request sent, without the scheme. */
  private static String plaintext(Seeded token) {
    return token.header().substring("Bearer ".length());
  }

  /** The 8-character lookup prefix inside the plaintext token. */
  private static String prefixOf(Seeded token) {
    return plaintext(token).substring("ek_".length(), "ek_".length() + 8);
  }

  /** The body without its {@code instance} member, which echoes the request path. */
  private static String withoutInstance(String body) {
    return body.replaceAll("\"instance\":\"[^\"]*\",?", "");
  }

  private static List<String> sessionCookies(MvcResult result) {
    return result.getResponse().getHeaders(SET_COOKIE).stream()
        .filter(cookie -> cookie.startsWith("SESSION="))
        .toList();
  }

  private void storeLogs(String runId, int from, int to) {
    List<GenerationRunLog> lines = new ArrayList<>();
    for (int seq = from; seq <= to; seq++) {
      lines.add(
          new GenerationRunLog(runId, seq, BASE.plusSeconds(seq), "INFO", null, "line " + seq));
    }
    logs.saveAll(lines);
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }

  private static String body(MvcResult result) {
    return new String(result.getResponse().getContentAsByteArray(), UTF_8);
  }

  /** The stream has ended: the emitter completed, so the async request has a result. */
  private static void assertCompleted(MvcResult stream) throws Exception {
    assertThat(stream.getAsyncResult(5_000)).isNull();
  }

  /** Waits up to ten seconds for the condition, and fails if it never holds. */
  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + 10_000_000_000L;
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      Thread.sleep(20);
    }
    assertThat(condition.getAsBoolean()).isTrue();
  }

  private static void signIn(TokenAuthentication authentication) {
    TestSecurityContextHolder.setAuthentication(authentication);
  }

  private static TokenAuthentication token(String orgId, TokenScope... scopes) {
    return new TokenAuthentication(new TokenPrincipal(TOKEN_ID, orgId, Set.of(scopes)));
  }

  private Organization org(String slug) {
    return organizations.save(new Organization(null, null, "vcs-" + slug, slug, slug, false, null));
  }
}
