package dev.emitkit.api.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.webhooks.WebhookDispatcher;
import dev.emitkit.api.webhooks.WebhookOutcome;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.AuditActorType;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * AUD-01: the {@link Audited} aspect writes one audit row per successful call, inside the caller's
 * transaction, attributed to the actor in scope. Rows are never deleted (the table is append-only),
 * so each test reads only the rows that carry its own unique target id.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class})
class AUD01AuditAspectIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class TestDoubles {

    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }

    @Bean
    AuditedSample auditedSample(JdbcTemplate jdbc) {
      return new AuditedSample(jdbc);
    }
  }

  /** A test-only service whose methods are audited, each inside its own transaction. */
  static class AuditedSample {

    private final JdbcTemplate jdbc;

    AuditedSample(JdbcTemplate jdbc) {
      this.jdbc = jdbc;
    }

    /** Writes a user row, then audits against a project that does not exist, so the audit fails. */
    @Transactional
    @Audited(
        action = "test.insertUser",
        targetType = "user",
        target = "#userId",
        org = "@auditScopes.orgOfProject('01MISSINGPROJECT0000000000')")
    public void insertUserThenAudit(String userId, long githubId) {
      jdbc.update(
          "insert into users (id, github_id, login, avatar_url, created_at, updated_at)"
              + " values (?, ?, ?, ?, now(), now())",
          userId,
          githubId,
          "user-" + userId,
          "https://avatars.example.com/u/" + githubId);
    }

    @Transactional
    @Audited(
        action = "test.create",
        targetType = "project",
        target = "#projectId",
        org = "#orgId",
        metadata = "{'echo': #result}")
    public String createProject(@Nullable String orgId, String projectId) {
      return projectId;
    }

    @Transactional
    @Audited(action = "test.fail", targetType = "project", target = "#projectId", org = "#orgId")
    public void failProject(@Nullable String orgId, String projectId) {
      throw new IllegalStateException("the audited work failed");
    }

    @Transactional
    @Audited(
        action = "test.scoped",
        targetType = "project",
        target = "#projectId",
        org = "@auditScopes.orgOfProject(#projectId)")
    public void scopedProject(String projectId) {}

    @Transactional
    @Audited(
        action = "test.scopedRun",
        targetType = "run",
        target = "#runId",
        org = "@auditScopes.orgOfRun(#runId)")
    public void scopedRun(String runId) {}
  }

  @Autowired private MockMvc mvc;
  @Autowired private AuditedSample auditedSample;
  @Autowired private AuditRecorder recorder;
  @Autowired private AuditScopes scopes;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private SecretCipher cipher;
  @Autowired private ProjectRepository projects;
  @Autowired private OrganizationRepository organizations;
  @Autowired private UserRepository users;
  @Autowired private GenerationRunRepository runs;
  @MockitoBean private WebhookDispatcher dispatcher;

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void auditedMethod_writesOneRowWithActorTargetAndOrg() {
    String orgId = Ids.newUlid();
    String projectId = Ids.newUlid();
    // Spring's test listener binds a mock request to every test thread; unbind it so no request is.
    RequestContextHolder.resetRequestAttributes();

    auditedSample.createProject(orgId, projectId);

    Map<String, Object> row = onlyRowFor(projectId);
    assertThat(row)
        .containsEntry("org_id", orgId)
        .containsEntry("actor_type", "SYSTEM")
        .containsEntry("actor_id", null)
        .containsEntry("action", "test.create")
        .containsEntry("target_type", "project")
        .containsEntry("target_id", projectId)
        .containsEntry("ip", null)
        .containsEntry("user_agent", null);
    assertThat((String) row.get("metadata")).contains(projectId);
  }

  @Test
  void throwingMethod_writesNoRow() {
    String projectId = Ids.newUlid();

    assertThatThrownBy(() -> auditedSample.failProject(Ids.newUlid(), projectId))
        .isInstanceOf(IllegalStateException.class);

    assertThat(rowsFor(projectId)).isEmpty();
  }

  @Test
  void rollbackOfCallerTransaction_removesAuditRow() {
    String projectId = Ids.newUlid();
    TransactionTemplate caller = new TransactionTemplate(transactions);

    assertThatThrownBy(() ->
            caller.executeWithoutResult(status -> {
              auditedSample.createProject(Ids.newUlid(), projectId);
              throw new IllegalStateException("the caller failed after the audited call");
            }))
        .isInstanceOf(IllegalStateException.class);

    assertThat(rowsFor(projectId)).isEmpty();
  }

  @Test
  void recordWithoutTransaction_failsFast() {
    String targetId = Ids.newUlid();

    assertThatThrownBy(
            () -> recorder.record(Ids.newUlid(), "test.direct", null, targetId, Map.of()))
        .isInstanceOf(IllegalTransactionStateException.class);

    assertThat(rowsFor(targetId)).isEmpty();
  }

  @Test
  void nullOrgExpression_writesPlatformRow() {
    String projectId = Ids.newUlid();

    auditedSample.createProject(null, projectId);

    assertThat(onlyRowFor(projectId)).containsEntry("org_id", null);
  }

  @Test
  void noAuthenticatedUser_actorIsSystemWithNullId() {
    String projectId = Ids.newUlid();

    auditedSample.createProject(Ids.newUlid(), projectId);

    assertThat(onlyRowFor(projectId))
        .containsEntry("actor_type", "SYSTEM")
        .containsEntry("actor_id", null);
  }

  @Test
  void sessionUser_actorIsUserWithUserId() {
    String userId = Ids.newUlid();
    String projectId = Ids.newUlid();
    signIn(userId);

    auditedSample.createProject(Ids.newUlid(), projectId);

    assertThat(onlyRowFor(projectId))
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", userId);
  }

  @Test
  void openActorContext_overridesSession() {
    String projectId = Ids.newUlid();
    signIn(Ids.newUlid());

    try (var ignored = AuditActorContext.open(AuditActorType.TOKEN, "tok1")) {
      auditedSample.createProject(Ids.newUlid(), projectId);
    }

    assertThat(onlyRowFor(projectId))
        .containsEntry("actor_type", "TOKEN")
        .containsEntry("actor_id", "tok1");
  }

  @Test
  void webhookRequest_actorIsWebhook() throws Exception {
    Project project = connectedProject("webhook-secret");
    when(dispatcher.handle(any(), any())).thenAnswer(invocation -> handledBy(invocation));

    mvc.perform(signedPush(project.getRepoFullName(), "webhook-secret")).andExpect(status().isOk());

    assertThat(onlyRowFor(project.getId()))
        .containsEntry("actor_type", "WEBHOOK")
        .containsEntry("actor_id", null);
  }

  @Test
  void requestMetadata_ipAndUserAgentAreTruncated() throws Exception {
    Project project = connectedProject("webhook-secret");
    String longIp = "1".repeat(60);
    String longUserAgent = "a".repeat(600);
    when(dispatcher.handle(any(), any())).thenAnswer(invocation -> handledBy(invocation));

    mvc.perform(
            signedPush(project.getRepoFullName(), "webhook-secret")
                .with(request -> {
                  request.setRemoteAddr(longIp);
                  return request;
                })
                .header("User-Agent", longUserAgent))
        .andExpect(status().isOk());

    assertThat(onlyRowFor(project.getId()))
        .containsEntry("ip", "1".repeat(45))
        .containsEntry("user_agent", "a".repeat(512));
  }

  @Test
  void beanReferenceInOrgExpression_resolvesOrgFromProject() {
    Project project = connectedProject("webhook-secret");

    auditedSample.scopedProject(project.getId());

    assertThat(onlyRowFor(project.getId())).containsEntry("org_id", project.getOrgId());
  }

  @Test
  void beanReferenceInOrgExpression_resolvesOrgFromRun() {
    Project project = connectedProject("webhook-secret");
    String runId = insertRun(project);

    auditedSample.scopedRun(runId);

    assertThat(onlyRowFor(runId)).containsEntry("org_id", project.getOrgId());
  }

  @Test
  void auditScopes_missingProject_isNotFound() {
    assertThatThrownBy(() -> scopes.orgOfProject(Ids.newUlid()))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
  }

  @Test
  void auditScopes_missingRun_isNotFound() {
    assertThatThrownBy(() -> scopes.orgOfRun(Ids.newUlid()))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
  }

  @Test
  void softDeletedProject_stillResolvesOrgForProjectAndRun() {
    Project project = connectedProject("webhook-secret");
    String runId = insertRun(project);
    softDelete(project);

    assertThat(projects.findById(project.getId())).isEmpty();
    assertThat(scopes.orgOfProject(project.getId())).isEqualTo(project.getOrgId());
    assertThat(scopes.orgOfRun(runId)).isEqualTo(project.getOrgId());
  }

  @Test
  void softDeletedProject_auditRowIsStillWritten() {
    Project project = connectedProject("webhook-secret");
    softDelete(project);

    auditedSample.scopedProject(project.getId());

    assertThat(onlyRowFor(project.getId())).containsEntry("org_id", project.getOrgId());
  }

  @Test
  void auditScopes_seePendingWritesOfTheSameTransaction() {
    Project existing = connectedProject("webhook-secret");
    String configId = insertConfig(existing);
    TransactionTemplate caller = new TransactionTemplate(transactions);

    // Both rows are only queued for INSERT when the lookups run, so the lookups must flush first.
    caller.executeWithoutResult(status -> {
      Project created =
          projects.save(
              new Project(
                  null,
                  existing.getOrgId(),
                  "acme/pending-" + UUID.randomUUID(),
                  "openapi.yaml",
                  "main",
                  OutputMode.APPEND,
                  existing.getCreatedBy()));
      GenerationRun run =
          runs.save(
              new GenerationRun(null, existing.getId(), configId, RunTrigger.MANUAL, false, null));

      assertThat(scopes.orgOfProject(created.getId())).isEqualTo(existing.getOrgId());
      assertThat(scopes.orgOfRun(run.getId())).isEqualTo(existing.getOrgId());
    });
  }

  @Test
  void recordInReadOnlyTransaction_failsFast() {
    String targetId = Ids.newUlid();
    TransactionTemplate readOnly = new TransactionTemplate(transactions);
    readOnly.setReadOnly(true);

    assertThatThrownBy(() ->
            readOnly.executeWithoutResult(status ->
                recorder.record(Ids.newUlid(), "test.readOnly", null, targetId, Map.of())))
        .isInstanceOf(IllegalStateException.class);

    assertThat(rowsFor(targetId)).isEmpty();
  }

  @Test
  void auditFailure_rollsBackTheBusinessWrite() {
    String userId = Ids.newUlid();
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);

    assertThatThrownBy(() -> auditedSample.insertUserThenAudit(userId, githubId))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));

    assertThat(
            jdbc.queryForObject("select count(*) from users where id = ?", Integer.class, userId))
        .isZero();
  }

  @Test
  void auditRow_visibleOnlyAfterCommit() {
    String projectId = Ids.newUlid();
    TransactionTemplate caller = new TransactionTemplate(transactions);

    caller.executeWithoutResult(status -> {
      auditedSample.createProject(Ids.newUlid(), projectId);
      // Another thread has no transaction bound, so it reads from a separate connection.
      int visibleElsewhere = CompletableFuture.supplyAsync(() -> rowsFor(projectId).size()).join();
      assertThat(visibleElsewhere).isZero();
    });

    assertThat(rowsFor(projectId)).hasSize(1);
  }

  /** Returns the outcome of the dispatcher's call, after the audited work for that project. */
  private WebhookOutcome handledBy(InvocationOnMock invocation) {
    Project handled = invocation.getArgument(0);
    auditedSample.createProject(handled.getOrgId(), handled.getId());
    return WebhookOutcome.ignored("test");
  }

  /** Soft-deletes the project as the app does: the row stays, and the entity hides it. */
  private void softDelete(Project project) {
    project.markDeleted(Instant.now());
    projects.save(project);
  }

  /** A config of {@code project}, inserted directly. */
  private String insertConfig(Project project) {
    String configId = Ids.newUlid();
    jdbc.update(
        "insert into project_configs (id, project_id, version, version_strategy, created_by,"
            + " created_at) values (?, ?, 1, 'EMITKIT_MANAGED', ?, now())",
        configId,
        project.getId(),
        project.getCreatedBy());
    return configId;
  }

  /** A run of {@code project}, inserted directly with the config it needs. */
  private String insertRun(Project project) {
    String configId = insertConfig(project);
    String runId = Ids.newUlid();
    jdbc.update(
        "insert into generation_runs (id, project_id, config_id, trigger, status, created_at)"
            + " values (?, ?, ?, 'MANUAL', 'SUCCESS', now())",
        runId,
        project.getId(),
        configId);
    return runId;
  }

  /** Makes the session principal the signed-in user with {@code userId}. */
  private static void signIn(String userId) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new EmitKitUser(userId, "octocat"), null, List.of()));
  }

  /** The one row written for {@code targetId}; fails when there is not exactly one. */
  private Map<String, Object> onlyRowFor(String targetId) {
    List<Map<String, Object>> rows = rowsFor(targetId);
    assertThat(rows).hasSize(1);
    return rows.getFirst();
  }

  private List<Map<String, Object>> rowsFor(String targetId) {
    return jdbc.queryForList(
        "select org_id, actor_type, actor_id, action, target_type, target_id,"
            + " metadata::text as metadata, ip, user_agent from audit_events where target_id = ?",
        targetId);
  }

  /** A GitHub push for {@code repo}, signed with {@code secret}, sent without a session. */
  private MockHttpServletRequestBuilder signedPush(String repo, String secret) throws Exception {
    byte[] body =
        ("{\"repository\":{\"full_name\":\"" + repo + "\"}}").getBytes(StandardCharsets.UTF_8);
    return post("/webhooks/github")
        .header("X-GitHub-Event", "push")
        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
        .header("X-Hub-Signature-256", sign(secret, body))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  /** Connects a new repository to a new organization, with its webhook secret encrypted. */
  private Project connectedProject(String secret) {
    String slug = UUID.randomUUID().toString();
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    Organization org =
        organizations.save(new Organization(null, null, slug, slug, slug, false, null));
    User creator =
        users.save(
            new User(
                null,
                githubId,
                "user-" + slug,
                null,
                null,
                "https://avatars.example.com/u/" + githubId));
    Project project =
        projects.save(
            new Project(
                null,
                org.getId(),
                "acme/widgets-" + UUID.randomUUID(),
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                creator.getId()));
    project.setWebhookSecretEnc(
        cipher.encrypt(
            secret, new SecretContext("projects", "webhook_secret_enc", project.getId())));
    return projects.save(project);
  }

  /** GitHub's X-Hub-Signature-256: {@code sha256=} and the hex HMAC-SHA256 of the raw body. */
  private static String sign(String secret, byte[] body) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
  }
}
