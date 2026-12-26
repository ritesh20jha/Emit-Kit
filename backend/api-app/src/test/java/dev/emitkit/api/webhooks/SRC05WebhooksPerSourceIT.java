package dev.emitkit.api.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.audit.AuditRecorder;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.messaging.GenerationJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutboxEventRepository;
import dev.emitkit.domain.OutputKind;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * SRC-05: a push to the default branch starts one run per REPO_FILE spec source whose file it
 * changed, and the answer lists those runs in the sources' creation order. A merged run tags its
 * version with its source's slugged tag. Runs against Postgres, Redis and RabbitMQ; the VCS
 * provider is an in-memory fake.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})
class SRC05WebhooksPerSourceIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String PATH = "/webhooks/github";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String SECRET = "src-05-webhook-secret";
  private static final String SPEC_PATH = "openapi.yaml";
  private static final String BILLING_PATH = "specs/billing.yaml";
  private static final String VERSION = "1.2.0";
  private static final Instant BEFORE_FIRST = Instant.parse("2026-02-01T10:00:00Z");
  private static final Instant FIRST = Instant.parse("2026-03-01T10:00:00Z");
  private static final Instant SECOND = Instant.parse("2026-03-02T10:00:00Z");

  /** The status and body the endpoint answered with. */
  private record Response(int status, String body) {}

  @Autowired private MockMvc mvc;
  @Autowired private SecretCipher cipher;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private OrganizationRepository organizations;
  @Autowired private UserRepository users;
  @Autowired private SpecSourceRepository sources;
  @Autowired private AmqpAdmin amqp;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private OutboxEventRepository outbox;

  @MockitoSpyBean private RabbitTemplate rabbit;
  @MockitoSpyBean private AuditRecorder recorder;
  @MockitoBean private VcsProvider vcsProvider;

  private InMemoryVcsClient vcs;

  @BeforeEach
  void emptyQueue() {
    amqp.purgeQueue(Queues.JOBS_QUEUE, false);
  }

  @BeforeEach
  void fakeVcs() {
    vcs = new InMemoryVcsClient();
    when(vcsProvider.forProject(anyString())).thenReturn(vcs);
  }

  @Test
  void pushTouchingBothSpecFiles_createsOneRunPerSource() throws Exception {
    Project project = connect(newRepo("both"));
    String billingId = billingSource(project).getId();
    String defaultId = defaultSourceId(project);
    // Billing is created before the default source, so creation order and id order disagree.
    setCreatedAt(billingId, BEFORE_FIRST);

    Response response = deliver("push", push(project.getRepoFullName(), SPEC_PATH, BILLING_PATH));

    assertThat(response.status()).isEqualTo(200);
    List<String> runIds = runIdsOf(response);
    assertThat(runIds).hasSize(2);
    assertThat(JsonPath.<String>read(response.body(), "$.runId")).isEqualTo(runIds.get(0));
    assertThat(JsonPath.<String>read(response.body(), "$.status")).isEqualTo("queued");
    assertThat(specSourceIds(runIds)).containsExactly(billingId, defaultId);
    assertThat(runsOf(project)).allMatch(run -> run.getTrigger() == RunTrigger.WEBHOOK);
    assertThat(publishedRunIds()).containsExactlyInAnyOrderElementsOf(runIds);
  }

  @Test
  void pushTouchingOnlyBillingSpec_createsOneRunForBilling() throws Exception {
    Project project = connect(newRepo("billing"));
    String billingId = billingSource(project).getId();

    Response response = deliver("push", push(project.getRepoFullName(), BILLING_PATH));

    assertThat(response.status()).isEqualTo(200);
    List<String> runIds = runIdsOf(response);
    assertThat(runIds).hasSize(1);
    assertThat(specSourceIds(runIds)).containsExactly(billingId);
    assertThat(runsOf(project)).hasSize(1);
    assertThat(publishedRunIds()).containsExactlyElementsOf(runIds);
  }

  @Test
  void pushNotTouchingAnySpec_ignoredSpecNotChanged() throws Exception {
    Project project = connect(newRepo("readme"));
    billingSource(project);

    Response response = deliver("push", push(project.getRepoFullName(), "README.md"));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body())
        .isEqualTo("{\"status\":\"ignored\",\"reason\":\"spec-not-changed\"}");
    assertThat(runsOf(project)).isEmpty();
    assertThat(publishedRunIds()).isEmpty();
  }

  @Test
  void urlSource_notMatchedByPush() throws Exception {
    Project project = connect(newRepo("url"));
    String defaultId = defaultSourceId(project);
    SpecSource feed =
        sources.save(
            new SpecSource(
                null,
                project.getId(),
                "feed",
                "feed",
                SpecSourceKind.URL,
                null,
                "https://specs.example.com/feed.json"));

    Response response = deliver("push", push(project.getRepoFullName(), SPEC_PATH));

    assertThat(response.status()).isEqualTo(200);
    List<String> runIds = runIdsOf(response);
    assertThat(specSourceIds(runIds)).containsExactly(defaultId);
    assertThat(runsOf(project))
        .extracting(GenerationRun::getSpecSourceId)
        .doesNotContain(feed.getId());
  }

  @Test
  void singleSourceProject_responseMatchesHook02() throws Exception {
    Project project = connect(newRepo("single"));

    Response response = deliver("push", push(project.getRepoFullName(), SPEC_PATH));

    assertThat(response.status()).isEqualTo(200);
    List<GenerationRun> created = runsOf(project);
    assertThat(created).hasSize(1);
    String runId = created.get(0).getId();
    assertThat(response.body())
        .isEqualTo(
            "{\"status\":\"queued\",\"runId\":\"" + runId + "\",\"runIds\":[\"" + runId + "\"]}");
    assertThat(publishedRunIds()).containsExactly(runId);
  }

  @Test
  void fanOut_secondRunFails_firstRunRolledBack() throws Exception {
    Project project = connect(newRepo("rollback"));
    String defaultId = defaultSourceId(project);
    String billingId = billingSource(project).getId();
    failRunOf(billingId);
    String delivery = UUID.randomUUID().toString();
    Map<String, Object> payload = push(project.getRepoFullName(), SPEC_PATH, BILLING_PATH);

    Response failed = deliver("push", payload, delivery);

    assertThat(failed.status()).isEqualTo(500);
    assertThat(runsOf(project)).isEmpty();
    assertThat(publishedRunIds()).isEmpty();

    // GitHub redelivers the same delivery once the failure is gone.
    reset(recorder);
    Response redelivered = deliver("push", payload, delivery);

    assertThat(redelivered.status()).isEqualTo(200);
    List<String> runIds = runIdsOf(redelivered);
    assertThat(specSourceIds(runIds)).containsExactly(defaultId, billingId);
    assertThat(runsOf(project)).hasSize(2);
    assertThat(publishedRunIds()).containsExactlyInAnyOrderElementsOf(runIds);
  }

  @Test
  void redeliveredDeliveryId_createsNoSecondFanOut() throws Exception {
    Project project = connect(newRepo("redeliver"));
    billingSource(project);
    String delivery = UUID.randomUUID().toString();
    Map<String, Object> payload = push(project.getRepoFullName(), SPEC_PATH, BILLING_PATH);

    Response first = deliver("push", payload, delivery);
    Response second = deliver("push", payload, delivery);

    assertThat(first.status()).isEqualTo(200);
    assertThat(second.status()).isEqualTo(200);
    assertThat(second.body()).isEqualTo("{\"status\":\"duplicate\"}");
    assertThat(runsOf(project)).hasSize(2);
    assertThat(publishedRunIds()).containsExactlyInAnyOrderElementsOf(runIdsOf(first));
  }

  @Test
  void fanOut_brokerDown_noRunLeftQueued() throws Exception {
    Project project = connect(newRepo("broker"));
    billingSource(project);
    doThrow(new AmqpConnectException(new IOException("broker down")))
        .when(rabbit)
        .convertAndSend(
            eq(Queues.JOBS_EXCHANGE), eq(Queues.JOBS_ROUTING_KEY), any(GenerationJob.class));

    Response response = deliver("push", push(project.getRepoFullName(), SPEC_PATH, BILLING_PATH));

    assertThat(response.status()).isEqualTo(500);
    List<GenerationRun> created = runsOf(project);
    assertThat(created).hasSize(2);
    assertThat(created).extracting(GenerationRun::getStatus).containsOnly(RunStatus.FAILED);
  }

  @Test
  void mergedDefaultRun_tagsSdkVersionUnchanged() throws Exception {
    String repo = newRepo("default-merge");
    Project project = connect(repo);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");

    Response response = deliver("pull_request", pullRequest(repo, "closed", true, run, merge));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(vcs.tags(repo)).containsOnly(entry("sdk/v" + VERSION, merge));
  }

  @Test
  void mergedBillingRun_tagsSlugged() throws Exception {
    String repo = newRepo("billing-merge");
    Project project = connect(repo);
    GenerationRun run = webhookRun(project, billingSource(project).getId());
    String merge = commit(repo, "merged");

    Response response = deliver("pull_request", pullRequest(repo, "closed", true, run, merge));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(vcs.tags(repo)).containsOnly(entry("billing-api/sdk/v" + VERSION, merge));
    assertThat(releaseTags(project)).containsExactly("billing-api/sdk/v" + VERSION);
  }

  @Test
  void mergedBillingRun_defaultTagExists_stillTagsBilling() throws Exception {
    String repo = newRepo("billing-default-exists");
    Project project = connect(repo);
    GenerationRun run = webhookRun(project, billingSource(project).getId());
    String earlier = commit(repo, "earlier");
    vcs.createTag(repo, "sdk/v" + VERSION, earlier);
    String merge = commit(repo, "merged");

    Response response = deliver("pull_request", pullRequest(repo, "closed", true, run, merge));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(vcs.tags(repo))
        .containsOnly(
            entry("sdk/v" + VERSION, earlier), entry("billing-api/sdk/v" + VERSION, merge));
  }

  @Test
  void mergedBillingRunWithMcpOutput_tagsSluggedMcp() throws Exception {
    String repo = newRepo("billing-mcp");
    Project project = connect(repo);
    ProjectConfig config = configs.findLatest(project.getId()).orElseThrow();
    config.setOutputs(List.of(OutputKind.SDK, OutputKind.MCP));
    configs.save(config);
    GenerationRun run = webhookRun(project, billingSource(project).getId());
    String merge = commit(repo, "merged");

    Response response = deliver("pull_request", pullRequest(repo, "closed", true, run, merge));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(vcs.tags(repo))
        .containsOnly(
            entry("billing-api/sdk/v" + VERSION, merge),
            entry("billing-api/mcp/v" + VERSION, merge));
  }

  @Test
  void tagExists_stillOk200() throws Exception {
    String repo = newRepo("billing-exists");
    Project project = connect(repo);
    GenerationRun run = webhookRun(project, billingSource(project).getId());
    String earlier = commit(repo, "earlier");
    vcs.createTag(repo, "billing-api/sdk/v" + VERSION, earlier);
    String merge = commit(repo, "merged");

    Response response = deliver("pull_request", pullRequest(repo, "closed", true, run, merge));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"tag-exists\"}");
    assertThat(vcs.tags(repo)).containsOnly(entry("billing-api/sdk/v" + VERSION, earlier));
  }

  /**
   * Makes the create of the run of {@code sourceId} fail after the run is saved: its audit row is
   * written inside create, so the failure rolls back the whole fan-out. The stub is set inside a
   * transaction because the recorder requires one, even to stub.
   */
  private void failRunOf(String sourceId) {
    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            doAnswer(
                    invocation -> {
                      String runId = invocation.getArgument(3);
                      boolean ofSource =
                          runs.findById(runId)
                              .map(run -> sourceId.equals(run.getSpecSourceId()))
                              .orElse(false);
                      if (ofSource) {
                        throw new AppException(ErrorCode.INTERNAL, "billing run failed");
                      }
                      return invocation.callRealMethod();
                    })
                .when(recorder)
                .record(any(), eq("run.trigger"), any(), any(), any()));
  }

  /** A new repository in the fake VCS, named uniquely so no test sees another's data. */
  private String newRepo(String purpose) {
    String name = purpose + "-" + UUID.randomUUID();
    vcs.createRepo("acme", name, false);
    return "acme/" + name;
  }

  /**
   * Connects a project with a webhook secret and a config, in append mode. Its default source sorts
   * first: it is created at {@link #FIRST}.
   */
  private Project connect(String repo) {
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
                null, org.getId(), repo, SPEC_PATH, "main", OutputMode.APPEND, creator.getId()));
    project.setWebhookSecretEnc(
        cipher.encrypt(
            SECRET, new SecretContext("projects", "webhook_secret_enc", project.getId())));
    project = projects.save(project);
    jdbc.update(
        "update spec_sources set created_at = ? where project_id = ? and slug = ?",
        Timestamp.from(FIRST),
        project.getId(),
        SpecSource.DEFAULT_SLUG);
    configs.save(
        new ProjectConfig(null, project.getId(), 1, VersionStrategy.SPEC_VERSION, creator.getId()));
    return project;
  }

  /** A REPO_FILE source at {@link #BILLING_PATH}, created after the default source. */
  private SpecSource billingSource(Project project) {
    SpecSource source =
        sources.save(
            new SpecSource(
                null,
                project.getId(),
                "billing-api",
                "billing-api",
                SpecSourceKind.REPO_FILE,
                BILLING_PATH,
                null));
    setCreatedAt(source.getId(), SECOND);
    return source;
  }

  private void setCreatedAt(String sourceId, Instant createdAt) {
    jdbc.update(
        "update spec_sources set created_at = ? where id = ?", Timestamp.from(createdAt), sourceId);
  }

  private String defaultSourceId(Project project) {
    return sources.findDefault(project.getId()).orElseThrow().getId();
  }

  /** A run the worker has versioned at {@link #VERSION}, on the spec source {@code sourceId}. */
  private GenerationRun webhookRun(Project project, String sourceId) {
    ProjectConfig config = configs.findLatest(project.getId()).orElseThrow();
    GenerationRun run =
        new GenerationRun(null, project.getId(), config.getId(), RunTrigger.WEBHOOK, false, null);
    run.setSpecSourceId(sourceId);
    run.setSdkVersion(VERSION);
    return runs.save(run);
  }

  /** A commit on the repository's default branch, which the fake returns as its sha. */
  private String commit(String repo, String message) {
    return vcs.putFile(repo, "file-" + UUID.randomUUID() + ".txt", message, null, message, "main")
        .sha();
  }

  /** A pull_request payload for a run's branch, merged or closed as told. */
  private static Map<String, Object> pullRequest(
      String repo, String action, boolean merged, GenerationRun run, String sha) {
    return Map.of(
        "action", action,
        "repository", Map.of("full_name", repo),
        "pull_request",
            Map.of(
                "merged", merged,
                "merge_commit_sha", sha,
                "head", Map.of("ref", "emitkit/run-" + run.getId())));
  }

  /** The tags of the ReleaseTagged events in the outbox for {@code project}. */
  private List<String> releaseTags(Project project) {
    return outbox.findAll().stream()
        .filter(row -> "ReleaseTagged".equals(row.getType()))
        .map(row -> JSON.readTree(row.getPayload()).get("data"))
        .filter(data -> project.getId().equals(data.get("projectId").asString()))
        .map(data -> data.get("tag").asString())
        .toList();
  }

  private List<GenerationRun> runsOf(Project project) {
    return runs.findAll().stream()
        .filter(run -> run.getProjectId().equals(project.getId()))
        .toList();
  }

  /** The spec source of each run, in the order the run ids are given. */
  private List<String> specSourceIds(List<String> runIds) {
    return runIds.stream().map(id -> runs.findById(id).orElseThrow().getSpecSourceId()).toList();
  }

  private static List<String> runIdsOf(Response response) {
    return JsonPath.read(response.body(), "$.runIds");
  }

  /** The run ids of the jobs waiting on the queue, drained in the order they were sent. */
  private List<String> publishedRunIds() {
    List<String> ids = new ArrayList<>();
    while (rabbit.receiveAndConvert(Queues.JOBS_QUEUE, 1000) instanceof GenerationJob job) {
      ids.add(job.runId());
    }
    return ids;
  }

  /** A push payload that changes exactly {@code changedPaths}, all in one commit. */
  private static Map<String, Object> push(String repo, String... changedPaths) {
    return Map.of(
        "ref", "refs/heads/main",
        "repository", Map.of("full_name", repo),
        "commits",
            List.of(
                Map.of(
                    "added", List.of(), "modified", List.of(changedPaths), "removed", List.of())));
  }

  private Response deliver(String event, Map<String, Object> payload) throws Exception {
    return deliver(event, payload, UUID.randomUUID().toString());
  }

  /** Sends a delivery as GitHub would, with no CSRF token and no session. */
  private Response deliver(String event, Map<String, Object> payload, String deliveryId)
      throws Exception {
    byte[] body = JSON.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
    MvcResult result =
        mvc.perform(
                post(PATH)
                    .header("X-GitHub-Event", event)
                    .header("X-GitHub-Delivery", deliveryId)
                    .header("X-Hub-Signature-256", sign(SECRET, body))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andReturn();
    return new Response(
        result.getResponse().getStatus(), result.getResponse().getContentAsString());
  }

  /** GitHub's X-Hub-Signature-256: {@code sha256=} and the hex HMAC-SHA256 of the raw body. */
  private static String sign(String secret, byte[] body) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
  }
}
