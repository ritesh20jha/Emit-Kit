package dev.emitkit.api.publishing;

import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.messaging.PublishJob;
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
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishCredential;
import dev.emitkit.domain.PublishCredentialRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.PublishRegistry;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PUB-07 task 1: a merged pull request queues one publish job per enabled ON_MERGE target of the
 * run's spec source. A job is QUEUED in its row and sent once, after the commit. Behind {@code
 * DIRECT_PUBLISH}. Runs against Postgres, Redis and RabbitMQ; the VCS provider is an in-memory
 * fake. Each test works on a fresh project, so rows and messages are told apart by their own ids.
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
class PUB07PublishTriggersIT {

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
  private static final String SECRET = "pub-07-webhook-secret";
  private static final String SPEC_PATH = "openapi.yaml";
  private static final String BILLING_PATH = "specs/billing.yaml";
  private static final String VERSION = "3.1.0";

  /** One GitHub delivery: its event, the raw JSON body, and the secret it is signed with. */
  private record Delivery(String event, String body, String signingSecret) {}

  /** The status and body the endpoint answered with. */
  private record Response(int status, String body) {}

  @Autowired private MockMvc mvc;
  @Autowired private SecretCipher cipher;
  @Autowired private FlagSwitch flags;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AmqpAdmin amqp;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private SpecSourceRepository sources;
  @Autowired private PublishCredentialRepository credentials;
  @Autowired private ProjectPublishTargetRepository targets;
  @Autowired private PublishJobRecordRepository jobs;
  @Autowired private OutboxEventRepository outbox;

  @MockitoBean private VcsProvider vcsProvider;
  @MockitoSpyBean private RabbitTemplate rabbit;

  private InMemoryVcsClient vcs;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(DIRECT_PUBLISH, true);
    amqp.purgeQueue(Queues.PUBLISH_QUEUE, false);
    vcs = new InMemoryVcsClient();
    when(vcsProvider.forProject(anyString())).thenReturn(vcs);
  }

  @Test
  void duplicateOnMerge_enqueuesOneJobPerTarget() throws Exception {
    String repo = newRepo("duplicate");
    Project project = connect(repo);
    ProjectPublishTarget npm =
        target(
            project,
            defaultSourceId(project),
            PublishGenerator.TYPESCRIPT,
            PublishMode.ON_MERGE,
            true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    Map<String, Object> payload = pullRequest(repo, "closed", true, run, merge);

    Response first = deliver(delivery("pull_request", payload));
    Response second = deliver(delivery("pull_request", payload));

    assertThat(first.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(second.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"tag-exists\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getTargetId()).isEqualTo(npm.getId());
    assertThat(rows.get(0).getStatus()).isEqualTo(PublishJobStatus.QUEUED);
    assertSent(rows.get(0).getId());
  }

  @Test
  void mergedEmitkitPr_enqueuesOnMergeTargetsOfThatSourceOnly() throws Exception {
    String repo = newRepo("source-only");
    Project project = connect(repo);
    String billing = billingSource(project).getId();
    ProjectPublishTarget billingNpm =
        target(project, billing, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    target(project, defaultSourceId(project), PublishGenerator.PYTHON, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, billing);
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getTargetId()).isEqualTo(billingNpm.getId());
    assertSent(rows.get(0).getId());
  }

  @Test
  void twoEnabledOnMergeTargets_twoJobsAndTwoMessages() throws Exception {
    String repo = newRepo("two-targets");
    Project project = connect(repo);
    String source = defaultSourceId(project);
    target(project, source, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    target(project, source, PublishGenerator.PYTHON, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, source);
    String merge = commit(repo, "merged");

    deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(2);
    assertThat(rows.stream().map(PublishJobRecord::getTargetId).toList()).doesNotHaveDuplicates();
    assertSent(rows.get(0).getId(), rows.get(1).getId());
    assertThat(queuedJobIdsOf(List.of(rows.get(0).getId(), rows.get(1).getId())))
        .containsExactlyInAnyOrder(rows.get(0).getId(), rows.get(1).getId());
  }

  @Test
  void manualTarget_notEnqueuedOnMerge() throws Exception {
    String repo = newRepo("manual");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.MANUAL, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void disabledTarget_notEnqueued() throws Exception {
    String repo = newRepo("disabled");
    Project project = connect(repo);
    target(
        project,
        defaultSourceId(project),
        PublishGenerator.TYPESCRIPT,
        PublishMode.ON_MERGE,
        false);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void targetOfOtherSource_notEnqueued() throws Exception {
    String repo = newRepo("other-source");
    Project project = connect(repo);
    target(
        project,
        billingSource(project).getId(),
        PublishGenerator.TYPESCRIPT,
        PublishMode.ON_MERGE,
        true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void flagOff_noJobsCreated() throws Exception {
    String repo = newRepo("flag-off");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    flags.set(DIRECT_PUBLISH, false);

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(vcs.tags(repo)).containsKey("sdk/v" + VERSION);
    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void tagAlreadyExistsButNoJobYet_stillEnqueues() throws Exception {
    String repo = newRepo("tag-no-job");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String earlier = commit(repo, "earlier");
    vcs.createTag(repo, "sdk/v" + VERSION, earlier);
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"tag-exists\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getStatus()).isEqualTo(PublishJobStatus.QUEUED);
    assertSent(rows.get(0).getId());
  }

  @Test
  void redeliveryAfterJobSucceeded_enqueuesNothing() throws Exception {
    String repo = newRepo("succeeded");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    Map<String, Object> payload = pullRequest(repo, "closed", true, run, merge);
    deliver(delivery("pull_request", payload));
    PublishJobRecord job = jobsOf(run).get(0);
    job.finish(PublishJobStatus.SUCCEEDED, "https://registry.example.com/pkg", null, Instant.now());
    jobs.saveAndFlush(job);

    Response again = deliver(delivery("pull_request", payload));

    assertThat(again.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"tag-exists\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertSent(job.getId());
  }

  @Test
  void messageSentOnlyAfterCommit() throws Exception {
    String repo = newRepo("after-commit");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    List<Boolean> rowVisibleAtSend = new ArrayList<>();
    doAnswer(
            invocation -> {
              PublishJob message = invocation.getArgument(2);
              rowVisibleAtSend.add(jobRowCommitted(message.jobId()));
              return invocation.callRealMethod();
            })
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));

    deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(rowVisibleAtSend).containsExactly(true);
    assertSent(jobsOf(run).get(0).getId());
  }

  @Test
  void failedSend_marksJobFailed_andWebhookAnswers500() throws Exception {
    String repo = newRepo("failed-send");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    doThrow(new AmqpConnectException(new IOException("broker down")))
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));

    Response response;
    try {
      response = deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));
    } finally {
      // Put the spy back so the send works for the tests after this one.
      doCallRealMethod()
          .when(rabbit)
          .convertAndSend(
              eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    }

    assertThat(response.status()).isEqualTo(500);
    String jobId = jobsOf(run).get(0).getId();
    // The test thread holds no transaction once the request has returned, so these reads see
    // only what committed.
    Map<String, Object> row =
        jdbc.queryForMap("select status, finished_at from publish_jobs where id = ?", jobId);
    assertThat(row.get("status")).isEqualTo("FAILED");
    assertThat(row.get("finished_at")).isNotNull();
    List<JsonNode> events = publishFinishedFor(jobId);
    assertThat(events).hasSize(1);
    assertThat(events.get(0).get("status").asString()).isEqualTo("FAILED");
    assertThat(events.get(0).get("failureCode").asString()).isEqualTo("INTERNAL");
  }

  /** A new repository in the fake VCS, named uniquely so no test sees another's data. */
  private String newRepo(String purpose) {
    String name = purpose + "-" + UUID.randomUUID();
    vcs.createRepo("acme", name, false);
    return "acme/" + name;
  }

  /** A commit on the repository's default branch, which the fake returns as its sha. */
  private String commit(String repo, String message) {
    return vcs.putFile(repo, "file-" + UUID.randomUUID() + ".txt", message, null, message, "main")
        .sha();
  }

  /** A project with a webhook secret and an SDK output, and its default spec source. */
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
    ProjectConfig config =
        new ProjectConfig(null, project.getId(), 1, VersionStrategy.SPEC_VERSION, creator.getId());
    config.setOutputs(List.of(OutputKind.SDK));
    configs.save(config);
    return project;
  }

  private String defaultSourceId(Project project) {
    return sources.findDefault(project.getId()).orElseThrow().getId();
  }

  /** A REPO_FILE source at {@link #BILLING_PATH}, next to the default source. */
  private SpecSource billingSource(Project project) {
    return sources.save(
        new SpecSource(
            null,
            project.getId(),
            "billing-api",
            "billing-api",
            SpecSourceKind.REPO_FILE,
            BILLING_PATH,
            null));
  }

  /** A publish credential of the project's organization, for the registry of {@code generator}. */
  private PublishCredential credential(Project project, PublishRegistry registry) {
    return credentials.save(
        new PublishCredential(
            null,
            project.getOrgId(),
            registry,
            "cred-" + UUID.randomUUID(),
            "ciphertext-not-read-here",
            "{}",
            project.getCreatedBy()));
  }

  /** A target of the project, enabled or not as told, with a credential for its registry. */
  private ProjectPublishTarget target(
      Project project,
      String sourceId,
      PublishGenerator generator,
      PublishMode mode,
      boolean enabled) {
    String credentialId = credential(project, generator.registry()).getId();
    ProjectPublishTarget target =
        new ProjectPublishTarget(null, project.getId(), sourceId, generator, credentialId, mode);
    target.setEnabled(enabled);
    return targets.saveAndFlush(target);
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

  private List<PublishJobRecord> jobsOf(GenerationRun run) {
    return jobs.findByRunId(run.getId());
  }

  /**
   * Whether the job's row is committed, as another connection sees it. The count runs on a new
   * thread: on the request thread, JDBC would reuse the open transaction of {@code enqueueOnMerge},
   * which has not committed yet, and see its own uncommitted row.
   */
  private boolean jobRowCommitted(String jobId) {
    Integer count =
        CompletableFuture.supplyAsync(() ->
                jdbc.queryForObject(
                    "select count(*) from publish_jobs where id = ?", Integer.class, jobId))
            .join();
    return count != null && count == 1;
  }

  /**
   * Asserts that exactly {@code jobIds} were sent to the publish exchange, each once. Messages of
   * other runs are not counted: the spy sees only this test's sends.
   */
  private void assertSent(String... jobIds) {
    verify(rabbit, times(jobIds.length))
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    for (String jobId : jobIds) {
      verify(rabbit, times(1))
          .convertAndSend(
              eq(Queues.PUBLISH_EXCHANGE),
              eq(Queues.PUBLISH_ROUTING_KEY),
              eq(new PublishJob(jobId, 1)));
    }
  }

  /** Drains the publish queue and returns the ids in {@code own} that were waiting on it. */
  private List<String> queuedJobIdsOf(Collection<String> own) {
    List<String> ids = new ArrayList<>();
    while (rabbit.receiveAndConvert(Queues.PUBLISH_QUEUE, 1000) instanceof PublishJob job) {
      if (own.contains(job.jobId())) {
        ids.add(job.jobId());
      }
    }
    return ids;
  }

  /** The PublishFinished event data for one job, as committed to the outbox. */
  private List<JsonNode> publishFinishedFor(String jobId) {
    return outbox.findAll().stream()
        .filter(row -> "PublishFinished".equals(row.getType()))
        .map(row -> JSON.readTree(row.getPayload()).get("data"))
        .filter(data -> jobId.equals(data.get("publishJobId").asString()))
        .toList();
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

  private static Delivery delivery(String event, Map<String, Object> payload) {
    return new Delivery(event, JSON.writeValueAsString(payload), SECRET);
  }

  /** Sends a delivery as GitHub would, with a fresh delivery id and no session. */
  private Response deliver(Delivery delivery) throws Exception {
    byte[] body = delivery.body().getBytes(StandardCharsets.UTF_8);
    MvcResult result =
        mvc.perform(
                post(PATH)
                    .header("X-GitHub-Event", delivery.event())
                    .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                    .header("X-Hub-Signature-256", sign(delivery.signingSecret(), body))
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
