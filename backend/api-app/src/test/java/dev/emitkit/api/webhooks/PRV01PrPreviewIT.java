package dev.emitkit.api.webhooks;

import static dev.emitkit.common.flags.FeatureFlag.PR_PREVIEWS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.PrPreviews;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.vcs.PullRequestFile;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import dev.emitkit.vcs.fake.InMemoryVcsClient.Call;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * PRV-01: the {@code pr_previews} project setting, read with the project and changed with {@code
 * PATCH /api/v1/projects/{id}/settings} behind the {@code PR_PREVIEWS} flag; and the preview runs a
 * pull_request delivery queues, one per changed spec source, superseding the older ones. Runs
 * against Postgres, Redis and RabbitMQ; the VCS provider is an in-memory fake.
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
class PRV01PrPreviewIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String PROJECT = "/api/v1/projects/{id}";
  private static final String SETTINGS = "/api/v1/projects/{id}/settings";
  private static final String PATH = "/webhooks/github";
  private static final String ON = "{\"prPreviews\":\"ON\"}";
  private static final String OFF = "{\"prPreviews\":\"OFF\"}";
  private static final String MISTYPED = "{\"prPreviews\":\"MAYBE\"}";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String SECRET = "prv-01-webhook-secret";
  private static final String SPEC_PATH = "openapi.yaml";
  private static final String BILLING_PATH = "billing/openapi.yaml";
  private static final int PR = 42;
  private static final String HEAD_SHA = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678";
  private static final String NEXT_SHA = "b2c3d4e5f60718293a4b5c6d7e8f901234567890";
  private static final Instant FIRST = Instant.parse("2026-03-01T10:00:00Z");
  private static final Instant SECOND = Instant.parse("2026-03-02T10:00:00Z");

  /** The methods of {@link InMemoryVcsClient} that only read; every other method writes. */
  private static final Set<String> READ_ONLY_METHODS =
      Set.of(
          "listOrgs",
          "listRepos",
          "getFile",
          "branchHead",
          "listBlobShas",
          "listComments",
          "listPullRequestFiles",
          "listTags",
          "rateLimit");

  /** The status and body the endpoint answered with. */
  private record Response(int status, String body) {}

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private SpecSourceRepository sources;
  @Autowired private SecretCipher cipher;
  @Autowired private PlatformTransactionManager transactions;

  @MockitoBean private VcsProvider vcsProvider;

  private InMemoryVcsClient vcs;
  private User octo;
  private Organization acme;
  private Project project;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    acme = newOrg();
    octo = newUser();
    orgMembers.save(new OrgMember(acme.getId(), octo.getId(), Role.ADMIN, RoleSource.SYNC));
    project = projects.save(newProject(acme, octo));
  }

  @BeforeEach
  void fakeVcs() {
    vcs = new InMemoryVcsClient();
    when(vcsProvider.forProject(anyString())).thenReturn(vcs);
  }

  @Test
  void newProject_defaultsToPrPreviewsOff() {
    String projectId = Ids.newUlid();
    jdbc.sql(
            "INSERT INTO projects (id, org_id, repo_full_name, spec_path, default_branch,"
                + " output_mode, created_by, created_at, updated_at)"
                + " VALUES (:id, :orgId, :repo, 'openapi.yaml', 'main', 'APPEND', :userId, now(),"
                + " now())")
        .param("id", projectId)
        .param("orgId", acme.getId())
        .param("repo", "acme/" + projectId)
        .param("userId", octo.getId())
        .update();

    assertThat(storedPrPreviews(projectId)).isEqualTo("OFF");
  }

  @Test
  void projectDetail_exposesPrPreviews() throws Exception {
    setStoredPrPreviews(project.getId(), "ON");

    mvc.perform(get(PROJECT, project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.prPreviews").value("ON"));
  }

  @Test
  void patchSettings_on_returns200AndPersists() throws Exception {
    flags.set(PR_PREVIEWS, true);

    patchSettings(octo, project.getId(), ON)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(project.getId()))
        .andExpect(jsonPath("$.prPreviews").value("ON"));

    assertThat(storedPrPreviews(project.getId())).isEqualTo("ON");
  }

  @Test
  void patchSettings_off_returns200AndPersistsOff() throws Exception {
    flags.set(PR_PREVIEWS, true);
    setStoredPrPreviews(project.getId(), "ON");

    patchSettings(octo, project.getId(), OFF)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.prPreviews").value("OFF"));

    assertThat(storedPrPreviews(project.getId())).isEqualTo("OFF");
  }

  @Test
  void patchSettings_unknownValue_returns400() throws Exception {
    flags.set(PR_PREVIEWS, true);

    patchSettings(octo, project.getId(), MISTYPED)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(storedPrPreviews(project.getId())).isEqualTo("OFF");
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"prPreviews\":null}"})
  void patchSettings_missingValue_returns400(String body) throws Exception {
    flags.set(PR_PREVIEWS, true);

    patchSettings(octo, project.getId(), body)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(storedPrPreviews(project.getId())).isEqualTo("OFF");
  }

  @Test
  void patchSettings_flagOff_returns404() throws Exception {
    patchSettings(octo, project.getId(), ON)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("project not found"));

    assertThat(storedPrPreviews(project.getId())).isEqualTo("OFF");
  }

  @Test
  void patchSettings_flagOff_invalidBody_returns404() throws Exception {
    patchSettings(octo, project.getId(), MISTYPED)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));

    assertThat(storedPrPreviews(project.getId())).isEqualTo("OFF");
  }

  @Test
  void patchSettings_flagAllowlistedForOrg_returns200() throws Exception {
    flags.allowOrgs(PR_PREVIEWS, acme.getId());

    patchSettings(octo, project.getId(), ON).andExpect(status().isOk());

    assertThat(storedPrPreviews(project.getId())).isEqualTo("ON");
  }

  @Test
  void patchSettings_missingProject_returns404() throws Exception {
    flags.set(PR_PREVIEWS, true);

    patchSettings(octo, Ids.newUlid(), ON)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("project not found"));
  }

  @Test
  void patchSettings_nonMember_returns404() throws Exception {
    flags.set(PR_PREVIEWS, true);
    User stranger = newUser();

    patchSettings(stranger, project.getId(), ON)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("project not found"));

    assertThat(storedPrPreviews(project.getId())).isEqualTo("OFF");
  }

  @Test
  void patchSettings_withoutConfigEdit_returns403() throws Exception {
    flags.set(PR_PREVIEWS, true);
    User editor = newUser();
    orgMembers.save(new OrgMember(acme.getId(), editor.getId(), Role.EDITOR, RoleSource.SYNC));

    patchSettings(editor, project.getId(), ON)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    assertThat(storedPrPreviews(project.getId())).isEqualTo("OFF");
  }

  // ---- preview runs queued by pull_request deliveries ----

  @Test
  void opened_createsOneDryRunPreviewPerChangedSpecSource() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("opened");
    Project connected = connect(repo, null);
    SpecSource billing = billingSource(connected, BILLING_PATH);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(BILLING_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    List<GenerationRun> created = previewRunsOf(connected);
    assertThat(created).hasSize(1);
    GenerationRun run = created.get(0);
    assertThat(run.getTrigger()).isEqualTo(RunTrigger.PR_PREVIEW);
    assertThat(run.isDryRun()).isTrue();
    assertThat(run.getSourceRef()).isEqualTo(HEAD_SHA);
    assertThat(run.getPreviewPrNumber()).isEqualTo(PR);
    assertThat(run.getSpecSourceId()).isEqualTo(billing.getId());
    assertThat(response.body()).isEqualTo(queuedBody(run.getId()));
  }

  @Test
  void synchronize_supersedesQueuedPreviewForSameSourceAndPr() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("sync");
    Project connected = connect(repo, null);
    String defaultId = defaultSourceId(connected);
    GenerationRun old = previewRun(connected, defaultId, PR, HEAD_SHA, RunStatus.QUEUED);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(runs.findById(old.getId()).orElseThrow().getStatus()).isEqualTo(RunStatus.CANCELLED);
    List<GenerationRun> queued = runsWithStatus(connected, RunStatus.QUEUED);
    assertThat(queued).hasSize(1);
    assertThat(queued.get(0).getSourceRef()).isEqualTo(NEXT_SHA);
    assertThat(queued.get(0).getSpecSourceId()).isEqualTo(defaultId);
    assertThat(queued.get(0).getPreviewPrNumber()).isEqualTo(PR);
  }

  @Test
  void supersede_doesNotTouchOtherPrsOrSources() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("others");
    Project connected = connect(repo, null);
    String defaultId = defaultSourceId(connected);
    SpecSource billing = billingSource(connected, BILLING_PATH);
    GenerationRun otherPr = previewRun(connected, defaultId, PR + 1, HEAD_SHA, RunStatus.QUEUED);
    GenerationRun otherSource =
        previewRun(connected, billing.getId(), PR, HEAD_SHA, RunStatus.QUEUED);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(statusOf(otherPr)).isEqualTo(RunStatus.QUEUED);
    assertThat(statusOf(otherSource)).isEqualTo(RunStatus.QUEUED);
    List<GenerationRun> created =
        previewRunsOf(connected).stream()
            .filter(run -> NEXT_SHA.equals(run.getSourceRef()))
            .toList();
    assertThat(created).hasSize(1);
    assertThat(created.get(0).getStatus()).isEqualTo(RunStatus.QUEUED);
    assertThat(created.get(0).getSpecSourceId()).isEqualTo(defaultId);
    assertThat(created.get(0).getPreviewPrNumber()).isEqualTo(PR);
  }

  @Test
  void supersede_runningPreview_getsCancelRequested() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("running");
    Project connected = connect(repo, null);
    GenerationRun running =
        previewRun(connected, defaultSourceId(connected), PR, HEAD_SHA, RunStatus.RUNNING);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA));

    assertThat(response.status()).isEqualTo(200);
    GenerationRun stored = runs.findById(running.getId()).orElseThrow();
    assertThat(stored.getStatus()).isEqualTo(RunStatus.RUNNING);
    assertThat(stored.isCancelRequested()).isTrue();
    assertThat(runsWithStatus(connected, RunStatus.QUEUED)).hasSize(1);
  }

  @Test
  void supersede_runningPreviewSupersededTwice_isCancelledAndAuditedOnce() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("running-twice");
    Project connected = connect(repo, null);
    GenerationRun running =
        previewRun(connected, defaultSourceId(connected), PR, HEAD_SHA, RunStatus.RUNNING);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    assertThat(deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA)).status())
        .isEqualTo(200);
    assertThat(deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA)).status())
        .isEqualTo(200);

    GenerationRun stored = runs.findById(running.getId()).orElseThrow();
    assertThat(stored.getStatus()).isEqualTo(RunStatus.RUNNING);
    assertThat(stored.isCancelRequested()).isTrue();
    assertThat(runAuditRows()).containsOnlyOnce("run.cancel run " + running.getId());
  }

  @Test
  void supersede_waitsForRowLock_andLeavesCommittedRunAlone() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("row-lock");
    Project connected = connect(repo, null);
    GenerationRun running =
        previewRun(connected, defaultSourceId(connected), PR, HEAD_SHA, RunStatus.RUNNING);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger finisherPid = new AtomicInteger();
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      // Another transaction locks the run's row, finishes the run, and holds the lock until
      // released.
      Future<?> finisher =
          pool.submit(() ->
              new TransactionTemplate(transactions)
                  .executeWithoutResult(status -> {
                    runs.findByIdForUpdate(running.getId())
                        .orElseThrow()
                        .setStatus(RunStatus.SUCCESS);
                    // Read on the transaction's own connection, so this is the session that
                    // holds the row lock.
                    finisherPid.set(backendPid());
                    locked.countDown();
                    awaitLatch(release);
                  }));
      awaitLocked(locked, finisher);
      Future<Response> delivery =
          pool.submit(
              (Callable<Response>)
                  () -> deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA)));
      awaitBlockedBy(finisherPid.get());
      release.countDown();
      finisher.get(60, TimeUnit.SECONDS);
      assertThat(delivery.get(60, TimeUnit.SECONDS).status()).isEqualTo(200);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    GenerationRun stored = runs.findById(running.getId()).orElseThrow();
    assertThat(stored.getStatus()).isEqualTo(RunStatus.SUCCESS);
    assertThat(stored.isCancelRequested()).isFalse();
    assertThat(runAuditRows()).doesNotContain("run.cancel run " + running.getId());
    List<GenerationRun> queued = runsWithStatus(connected, RunStatus.QUEUED);
    assertThat(queued).hasSize(1);
    assertThat(queued.get(0).getSourceRef()).isEqualTo(NEXT_SHA);
  }

  @Test
  void supersede_awaitingApprovalPreview_getsCancelled() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("approval");
    Project connected = connect(repo, null);
    GenerationRun waiting =
        previewRun(
            connected, defaultSourceId(connected), PR, HEAD_SHA, RunStatus.AWAITING_APPROVAL);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(statusOf(waiting)).isEqualTo(RunStatus.CANCELLED);
    assertThat(runsWithStatus(connected, RunStatus.QUEUED)).hasSize(1);
  }

  @Test
  void supersede_leavesNonPreviewRunOfSameSourceAlone() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("webhook-run");
    Project connected = connect(repo, null);
    ProjectConfig config = configs.findLatest(connected.getId()).orElseThrow();
    GenerationRun webhookRun =
        new GenerationRun(null, connected.getId(), config.getId(), RunTrigger.WEBHOOK, false, null);
    webhookRun.setSpecSourceId(defaultSourceId(connected));
    runs.save(webhookRun);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA));

    assertThat(response.status()).isEqualTo(200);
    GenerationRun stored = runs.findById(webhookRun.getId()).orElseThrow();
    assertThat(stored.getStatus()).isEqualTo(RunStatus.QUEUED);
    assertThat(stored.isCancelRequested()).isFalse();
    assertThat(previewRunsOf(connected)).hasSize(1);
  }

  @Test
  void supersede_writesOneRunTriggerRowAndOneRunCancelRow() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("audit");
    Project connected = connect(repo, null);
    GenerationRun old =
        previewRun(connected, defaultSourceId(connected), PR, HEAD_SHA, RunStatus.QUEUED);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA));

    assertThat(response.status()).isEqualTo(200);
    String created = JsonPath.read(response.body(), "$.runId");
    assertThat(runAuditRows())
        .containsExactlyInAnyOrder("run.trigger run " + created, "run.cancel run " + old.getId());
  }

  @Test
  void twoSourcesChanged_queuedListsBothRunIds() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("two");
    Project connected = connect(repo, null);
    String defaultId = defaultSourceId(connected);
    SpecSource billing = billingSource(connected, BILLING_PATH);
    setCreatedAt(defaultId, FIRST);
    vcs.setPullRequestFiles(
        repo,
        PR,
        List.of(
            new PullRequestFile(SPEC_PATH, "modified"),
            new PullRequestFile(BILLING_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    List<String> runIds = JsonPath.read(response.body(), "$.runIds");
    assertThat(runIds).hasSize(2);
    assertThat(runs.findById(runIds.get(0)).orElseThrow().getSpecSourceId()).isEqualTo(defaultId);
    assertThat(runs.findById(runIds.get(1)).orElseThrow().getSpecSourceId())
        .isEqualTo(billing.getId());
    assertThat(response.body()).isEqualTo(queuedBody(runIds.toArray(String[]::new)));
  }

  @Test
  void twoQuickSynchronizes_leaveOneQueuedRun() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("quick");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));
    // Both deliveries wait at the VCS provider lookup. That is not the last step before
    // createPreview: the file list and the sources query still run after it. So the barrier only
    // lines the two up roughly. The advisory lock in createPreview is what orders them.
    CyclicBarrier lined = new CyclicBarrier(2);
    when(vcsProvider.forProject(anyString()))
        .thenAnswer(invocation -> {
          lined.await(30, TimeUnit.SECONDS);
          return vcs;
        });
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<Response> first =
          pool.submit(
              (Callable<Response>)
                  () -> deliver("pull_request", pullRequest("synchronize", repo, PR, HEAD_SHA)));
      Future<Response> second =
          pool.submit(
              (Callable<Response>)
                  () -> deliver("pull_request", pullRequest("synchronize", repo, PR, NEXT_SHA)));
      assertThat(first.get(60, TimeUnit.SECONDS).status()).isEqualTo(200);
      assertThat(second.get(60, TimeUnit.SECONDS).status()).isEqualTo(200);
    } finally {
      pool.shutdownNow();
    }

    List<GenerationRun> previews = previewRunsOf(connected);
    assertThat(previews).hasSize(2);
    assertThat(runsWithStatus(connected, RunStatus.QUEUED)).hasSize(1);
    assertThat(runsWithStatus(connected, RunStatus.CANCELLED)).hasSize(1);
  }

  @Test
  void removedSpecFile_ignored() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("removed");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "removed")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body())
        .isEqualTo("{\"status\":\"ignored\",\"reason\":\"no-spec-changed\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
  }

  @Test
  void urlSource_neverMatches() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("url");
    Project connected = connect(repo, null);
    String defaultId = defaultSourceId(connected);
    SpecSource feed =
        sources.save(
            new SpecSource(
                null,
                connected.getId(),
                "feed",
                "feed",
                SpecSourceKind.URL,
                null,
                "https://specs.example.com/feed.json"));
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    List<GenerationRun> created = previewRunsOf(connected);
    assertThat(created).extracting(GenerationRun::getSpecSourceId).containsExactly(defaultId);
    assertThat(created).extracting(GenerationRun::getSpecSourceId).doesNotContain(feed.getId());
  }

  @Test
  void leadingSlashSpecPath_stillMatches() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("slash");
    Project connected = connect(repo, null);
    SpecSource billing = billingSource(connected, "/" + BILLING_PATH);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(BILLING_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    List<GenerationRun> created = previewRunsOf(connected);
    assertThat(created).hasSize(1);
    assertThat(created.get(0).getSpecSourceId()).isEqualTo(billing.getId());
  }

  @Test
  void flagAllowlistedOrg_createsPreview() throws Exception {
    flags.allowOrgs(PR_PREVIEWS, acme.getId());
    String repo = newRepo("allowlisted");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(previewRunsOf(connected)).hasSize(1);
  }

  @Test
  void reopened_isHandled() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("reopened");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("reopened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(previewRunsOf(connected)).hasSize(1);
  }

  @Test
  void closed_stillGoesToMergeTagHandler() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("closed");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("closed", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"not-merged\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
    assertThat(vcs.calls("listPullRequestFiles")).isEmpty();
  }

  @Test
  void changedFileNotASpec_ignored() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("readme");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile("README.md", "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body())
        .isEqualTo("{\"status\":\"ignored\",\"reason\":\"no-spec-changed\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
  }

  @Test
  void previewsOff_ignored() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("off");
    Project connected = connect(repo, null);
    setStoredPrPreviews(connected.getId(), "OFF");
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body())
        .isEqualTo("{\"status\":\"ignored\",\"reason\":\"pr-previews-off\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
    assertThat(vcs.calls("listPullRequestFiles")).isEmpty();
    verify(vcsProvider, never()).forProject(any());
  }

  @Test
  void flagOff_ignored() throws Exception {
    String repo = newRepo("flag-off");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body())
        .isEqualTo("{\"status\":\"ignored\",\"reason\":\"pr-previews-off\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
    assertThat(vcs.calls("listPullRequestFiles")).isEmpty();
    verify(vcsProvider, never()).forProject(any());
  }

  @Test
  void outputRepoPr_ignored() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String sourceRepo = newRepo("source");
    String outputRepo = newRepo("output");
    Project connected = connect(sourceRepo, outputRepo);
    vcs.setPullRequestFiles(outputRepo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", outputRepo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"repo\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
    assertThat(vcs.calls("listPullRequestFiles")).isEmpty();
    verify(vcsProvider, never()).forProject(any());
  }

  @Test
  void forkPr_ignored() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("fork");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response =
        deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA, "someone/fork"));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"fork\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
    assertThat(vcs.calls("listPullRequestFiles")).isEmpty();
    verify(vcsProvider, never()).forProject(any());
  }

  @Test
  void deletedHeadRepo_ignoredAsFork() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("deleted-head");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA, null));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"fork\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
    assertThat(vcs.calls("listPullRequestFiles")).isEmpty();
    verify(vcsProvider, never()).forProject(any());
  }

  @Test
  void malformedHeadSha_ignoredAsPayload() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("bad-sha");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, "not-a-sha"));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"payload\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
    assertThat(vcs.calls("listPullRequestFiles")).isEmpty();
    verify(vcsProvider, never()).forProject(any());
  }

  @Test
  void nonPositivePrNumber_ignoredAsPayload() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("bad-number");
    Project connected = connect(repo, null);
    vcs.setPullRequestFiles(repo, 0, List.of(new PullRequestFile(SPEC_PATH, "modified")));

    Response response = deliver("pull_request", pullRequest("opened", repo, 0, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"payload\"}");
    assertThat(previewRunsOf(connected)).isEmpty();
    assertThat(vcs.calls("listPullRequestFiles")).isEmpty();
    verify(vcsProvider, never()).forProject(any());
  }

  @Test
  void previewDelivery_makesNoVcsWrites() throws Exception {
    flags.set(PR_PREVIEWS, true);
    String repo = newRepo("read-only");
    connect(repo, null);
    vcs.setPullRequestFiles(repo, PR, List.of(new PullRequestFile(SPEC_PATH, "modified")));
    int before = vcs.calls().size();

    Response response = deliver("pull_request", pullRequest("opened", repo, PR, HEAD_SHA));

    assertThat(response.status()).isEqualTo(200);
    List<Call> delivered = vcs.calls().subList(before, vcs.calls().size());
    assertThat(delivered).extracting(Call::method).contains("listPullRequestFiles");
    assertThat(delivered).extracting(Call::method).isSubsetOf(READ_ONLY_METHODS);
  }

  /** A new repository in the fake VCS, named uniquely so no test sees another's data. */
  private String newRepo(String purpose) {
    String name = purpose + "-" + UUID.randomUUID();
    vcs.createRepo("acme", name, false);
    return "acme/" + name;
  }

  /**
   * Connects a project in the acme organization with a webhook secret and a config. Its default
   * source is created at {@link #FIRST}, and its PR previews are on. {@code outputRepo} makes it a
   * separate-output project, or null for append mode.
   */
  private Project connect(String repo, @Nullable String outputRepo) {
    Project created =
        new Project(
            null,
            acme.getId(),
            repo,
            SPEC_PATH,
            "main",
            outputRepo == null ? OutputMode.APPEND : OutputMode.SEPARATE,
            octo.getId());
    if (outputRepo != null) {
      created.setOutputRepoFullName(outputRepo);
    }
    created.setPrPreviews(PrPreviews.ON);
    Project saved = projects.save(created);
    saved.setWebhookSecretEnc(
        cipher.encrypt(SECRET, new SecretContext("projects", "webhook_secret_enc", saved.getId())));
    saved = projects.save(saved);
    jdbc.sql(
            "UPDATE spec_sources SET created_at = :createdAt WHERE project_id = :projectId AND slug = :slug")
        .param("createdAt", Timestamp.from(FIRST))
        .param("projectId", saved.getId())
        .param("slug", SpecSource.DEFAULT_SLUG)
        .update();
    configs.save(
        new ProjectConfig(null, saved.getId(), 1, VersionStrategy.SPEC_VERSION, octo.getId()));
    return saved;
  }

  /** A REPO_FILE source at {@code specPath}, created at {@link #SECOND}, after the default. */
  private SpecSource billingSource(Project project, String specPath) {
    SpecSource source =
        sources.save(
            new SpecSource(
                null,
                project.getId(),
                "billing-api",
                "billing-api",
                SpecSourceKind.REPO_FILE,
                specPath,
                null));
    setCreatedAt(source.getId(), SECOND);
    return source;
  }

  private void setCreatedAt(String sourceId, Instant createdAt) {
    jdbc.sql("UPDATE spec_sources SET created_at = :createdAt WHERE id = :id")
        .param("createdAt", Timestamp.from(createdAt))
        .param("id", sourceId)
        .update();
  }

  private String defaultSourceId(Project project) {
    return sources.findDefault(project.getId()).orElseThrow().getId();
  }

  /** A preview run of {@code sourceId} for pull request {@code prNumber}, in {@code status}. */
  private GenerationRun previewRun(
      Project project, String sourceId, int prNumber, String headSha, RunStatus status) {
    ProjectConfig config = configs.findLatest(project.getId()).orElseThrow();
    GenerationRun run =
        new GenerationRun(null, project.getId(), config.getId(), RunTrigger.PR_PREVIEW, true, null);
    run.setSpecSourceId(sourceId);
    run.setSourceRef(headSha);
    run.setPreviewPrNumber(prNumber);
    run.setStatus(status);
    return runs.save(run);
  }

  private RunStatus statusOf(GenerationRun run) {
    return runs.findById(run.getId()).orElseThrow().getStatus();
  }

  private List<GenerationRun> runsOf(Project project) {
    return runs.findAll().stream()
        .filter(run -> run.getProjectId().equals(project.getId()))
        .toList();
  }

  private List<GenerationRun> previewRunsOf(Project project) {
    return runsOf(project).stream()
        .filter(run -> run.getTrigger() == RunTrigger.PR_PREVIEW)
        .toList();
  }

  private List<GenerationRun> runsWithStatus(Project project, RunStatus status) {
    return previewRunsOf(project).stream().filter(run -> run.getStatus() == status).toList();
  }

  /**
   * Waits until some session is blocked by the session {@code pid}, which is what a select for
   * update on a row does while the session {@code pid} holds that row's lock. Polls the server's
   * activity view, and fails after 30 seconds.
   */
  private void awaitBlockedBy(int pid) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (blockedBy(pid) == 0) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("no session waited on backend " + pid);
      }
      Thread.sleep(20);
    }
  }

  private long blockedBy(int pid) {
    return jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE :pid = ANY(pg_blocking_pids(pid))")
        .param("pid", pid)
        .query(Long.class)
        .single();
  }

  /** The process id of the server session this code runs on. */
  private int backendPid() {
    return jdbc.sql("SELECT pg_backend_pid()").query(Integer.class).single();
  }

  /**
   * Waits until the finisher has locked the run and counted down {@code locked}. A finisher that
   * fails first fails the test with its own exception, not with a timeout.
   */
  private static void awaitLocked(CountDownLatch locked, Future<?> finisher) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    try {
      while (!locked.await(20, TimeUnit.MILLISECONDS)) {
        if (finisher.isDone() && locked.getCount() > 0) {
          finisher.get();
          throw new AssertionError("finisher ended without locking the run");
        }
        if (System.nanoTime() > deadline) {
          throw new AssertionError("run not locked in time");
        }
      }
    } catch (ExecutionException e) {
      throw new AssertionError("finisher failed before locking the run", e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** Waits for {@code latch} for up to a minute, failing the test if it is not counted down. */
  private static void awaitLatch(CountDownLatch latch) {
    try {
      if (!latch.await(60, TimeUnit.SECONDS)) {
        throw new AssertionError("latch not released in time");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** The run audit rows of the acme organization, as {@code action target_type target_id}. */
  private List<String> runAuditRows() {
    return jdbc.sql(
            "SELECT action || ' ' || target_type || ' ' || target_id FROM audit_events"
                + " WHERE org_id = :orgId AND action IN ('run.trigger', 'run.cancel')")
        .param("orgId", acme.getId())
        .query(String.class)
        .list();
  }

  /** The body a delivery queued {@code ids} with: the first run as runId, all of them as runIds. */
  private static String queuedBody(String... ids) {
    String all = Arrays.stream(ids).map(id -> "\"" + id + "\"").collect(Collectors.joining(","));
    return "{\"status\":\"queued\",\"runId\":\"" + ids[0] + "\",\"runIds\":[" + all + "]}";
  }

  /** A pull_request payload for {@code repo}, with the head in the same repository. */
  private static Map<String, Object> pullRequest(
      String action, String repo, int number, String headSha) {
    return pullRequest(action, repo, number, headSha, repo);
  }

  /**
   * A pull_request payload for {@code repo}, whose head is in {@code headRepo}. A null head repo is
   * one that was deleted, as GitHub sends it.
   */
  private static Map<String, Object> pullRequest(
      String action, String repo, int number, String headSha, @Nullable String headRepo) {
    Map<String, Object> head = new HashMap<>();
    head.put("sha", headSha);
    head.put("repo", headRepo == null ? null : Map.of("full_name", headRepo));
    return Map.of(
        "action",
        action,
        "number",
        number,
        "repository",
        Map.of("full_name", repo),
        "pull_request",
        Map.of(
            "number",
            number,
            "merged",
            false,
            "head",
            head,
            "base",
            Map.of("repo", Map.of("full_name", repo))));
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

  @Test
  void patchSettings_projectDeletedWhileWaiting_returns404AndStaysDeleted() throws Exception {
    flags.set(PR_PREVIEWS, true);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger deleterPid = new AtomicInteger();
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      // Another transaction locks the project's row and marks it deleted, holding the lock until
      // released.
      Future<?> deleter =
          pool.submit(() ->
              new TransactionTemplate(transactions)
                  .executeWithoutResult(status -> {
                    projects
                        .findByIdForUpdate(project.getId())
                        .orElseThrow()
                        .markDeleted(Instant.now());
                    deleterPid.set(backendPid());
                    locked.countDown();
                    awaitLatch(release);
                  }));
      awaitLocked(locked, deleter);
      Future<ResultActions> patch = pool.submit(() -> patchSettings(octo, project.getId(), ON));
      awaitBlockedBy(deleterPid.get());
      release.countDown();
      deleter.get(60, TimeUnit.SECONDS);
      patch
          .get(60, TimeUnit.SECONDS)
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.detail").value("project not found"));
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    Long deleted =
        jdbc.sql("SELECT count(*) FROM projects WHERE id = :id AND deleted_at IS NOT NULL")
            .param("id", project.getId())
            .query(Long.class)
            .single();
    assertThat(deleted).isEqualTo(1L);
    assertThat(storedPrPreviews(project.getId())).isEqualTo("OFF");
  }

  private ResultActions patchSettings(User user, String projectId, String body) throws Exception {
    return mvc.perform(
        patch(SETTINGS, projectId)
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  /** The stored value, read straight from the column rather than through the entity. */
  private String storedPrPreviews(String projectId) {
    return jdbc.sql("SELECT pr_previews FROM projects WHERE id = :id")
        .param("id", projectId)
        .query(String.class)
        .single();
  }

  private void setStoredPrPreviews(String projectId, String value) {
    jdbc.sql("UPDATE projects SET pr_previews = :value WHERE id = :id")
        .param("value", value)
        .param("id", projectId)
        .update();
  }

  private Organization newOrg() {
    String slug = UUID.randomUUID().toString();
    return organizations.save(new Organization(null, null, slug, slug, slug, false, null));
  }

  private User newUser() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    return users.save(
        new User(
            null, githubId, "user-" + githubId, null, null, "https://avatars.example.com/u/1"));
  }

  private Project newProject(Organization org, User creator) {
    String repo = "acme/" + UUID.randomUUID();
    return new Project(
        null, org.getId(), repo, "openapi.yaml", "main", OutputMode.APPEND, creator.getId());
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
