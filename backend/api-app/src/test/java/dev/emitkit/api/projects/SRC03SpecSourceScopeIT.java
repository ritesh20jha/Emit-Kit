package dev.emitkit.api.projects;

import static dev.emitkit.domain.Role.VIEWER;
import static dev.emitkit.domain.RunStatus.AWAITING_APPROVAL;
import static dev.emitkit.domain.RunStatus.QUEUED;
import static dev.emitkit.domain.RunStatus.SUCCESS;
import static dev.emitkit.domain.RunTrigger.MANUAL;
import static dev.emitkit.domain.RunTrigger.RERUN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.common.messaging.GenerationJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.GenerationRun;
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
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.RunApproval;
import dev.emitkit.domain.RunApprovalRepository;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.spec.diff.SpecDiffer;
import dev.emitkit.spec.model.ApiModelJson;
import dev.emitkit.spec.parse.ParseResult;
import dev.emitkit.spec.parse.SpecParser;
import dev.emitkit.vcs.GitBlob;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/**
 * SRC-03: the spec endpoints take a {@code specSource} and act on that source. Runs against
 * Postgres and Redis, with the VCS provider replaced by an in-memory fake that holds the spec
 * files.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})
class SRC03SpecSourceScopeIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final SpecParser PARSER = new SpecParser();
  private static final String SPEC_PATH = "openapi.yaml";
  private static final String SPEC =
      """
      openapi: 3.1.0
      info:
        title: Pets
        version: 1.2.3
      paths: {}
      """;
  private static final String BILLING_PATH = "specs/billing.yaml";
  private static final String BILLING =
      """
      openapi: 3.1.0
      info:
        title: Billing
        version: 4.0.0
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
  private static final String URL_SPEC =
      "{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"Feed\",\"version\":\"1.0.0\"},\"paths\":{}}";
  private static final String URL_SPEC_OLD =
      "{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"Old\",\"version\":\"0.9.0\"},\"paths\":{}}";
  private static final String UNKNOWN_SOURCE_ID = "01ZZZZZZZZZZZZZZZZZZZZZZZZ";
  private static final Instant T1 = Instant.parse("2026-03-01T10:00:00Z");
  private static final Instant T2 = Instant.parse("2026-03-02T10:00:00Z");

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private OAuthAccountRepository oauth;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private SpecSourceRepository sources;
  @Autowired private SpecSnapshotRepository snapshots;
  @Autowired private GenerationRunRepository generationRuns;
  @Autowired private RunApprovalRepository approvals;
  @Autowired private SdkVersionRepository sdkVersions;
  @Autowired private AmqpAdmin amqp;
  @Autowired private RabbitTemplate rabbit;

  @MockitoBean private VcsProvider vcsProvider;

  private InMemoryVcsClient vcs;

  @BeforeEach
  void resetData() {
    amqp.purgeQueue(Queues.JOBS_QUEUE, false);
    // Versions and approvals reference runs, and runs reference configs, so they go first.
    sdkVersions.deleteAll();
    approvals.deleteAll();
    generationRuns.deleteAllInBatch();
    configs.deleteAll();
    snapshots.deleteAll();
    projects.deleteAll();
    orgMembers.deleteAll();
    organizations.deleteAll();
    oauth.deleteAll();
    users.deleteAll();
    vcs = new InMemoryVcsClient();
    when(vcsProvider.forProject(anyString())).thenReturn(vcs);
    vcs.createRepo("acme", "api", false);
    vcs.putFile("acme/api", SPEC_PATH, SPEC, null, "add spec", "main");
    vcs.putFile("acme/api", BILLING_PATH, BILLING, null, "add billing spec", "main");
  }

  @Test
  void defaultSource_missingParam_specGetAndPutMatchV1() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);

    mvc.perform(get("/api/v1/projects/{id}/spec", project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content").value(SPEC))
        .andExpect(jsonPath("$.sha").value(GitBlob.sha(SPEC)))
        .andExpect(jsonPath("$.format").value("yaml"));

    mvc.perform(
            put("/api/v1/projects/{id}/spec", project.getId())
                .with(csrf())
                .with(signedInAs(octo))
                .contentType("application/json")
                .content(saveBody(EDITED, GitBlob.sha(SPEC), null, false)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.newSha").value(GitBlob.sha(EDITED)));

    assertThat(vcs.file("acme/api", SPEC_PATH).content()).isEqualTo(EDITED);
    assertThat(vcs.file("acme/api", BILLING_PATH).content()).isEqualTo(BILLING);
  }

  @Test
  void specGet_withSpecSourceParam_readsThatSourcesPath() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);

    mvc.perform(
            get("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", billing.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content").value(BILLING))
        .andExpect(jsonPath("$.sha").value(GitBlob.sha(BILLING)))
        .andExpect(jsonPath("$.format").value("yaml"));
  }

  @Test
  void specPut_withSpecSourceParam_writesThatSourcesPath() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);

    mvc.perform(
            put("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", billing.getId())
                .with(csrf())
                .with(signedInAs(octo))
                .contentType("application/json")
                .content(saveBody(EDITED, GitBlob.sha(BILLING), null, false)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.newSha").value(GitBlob.sha(EDITED)));

    assertThat(vcs.file("acme/api", BILLING_PATH).content()).isEqualTo(EDITED);
    assertThat(vcs.file("acme/api", SPEC_PATH).content()).isEqualTo(SPEC);
  }

  @Test
  void specGet_onUrlSource_returnsNewestSnapshot() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    SpecSource feed = urlSource(project, "feed", "https://example.com/feed.json");
    snapshot(project, feed, URL_SPEC_OLD);
    snapshot(project, feed, URL_SPEC);

    mvc.perform(
            get("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", feed.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content").value(URL_SPEC))
        .andExpect(jsonPath("$.sha").value(GitBlob.sha(URL_SPEC)))
        .andExpect(jsonPath("$.format").value("json"));
  }

  @Test
  void specGet_onUrlSourceWithoutSnapshot_returns404SpecNotFound() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    SpecSource feed = urlSource(project, "feed", "https://example.com/feed.yaml");

    mvc.perform(
            get("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", feed.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SPEC_NOT_FOUND"));
  }

  @Test
  void specPut_onUrlSource_returns409SpecReadOnly() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    SpecSource feed = urlSource(project, "feed", "https://example.com/feed.yaml");

    mvc.perform(
            put("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", feed.getId())
                .with(csrf())
                .with(signedInAs(octo))
                .contentType("application/json")
                .content(saveBody(EDITED, GitBlob.sha(SPEC), null, false)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SPEC_READ_ONLY"));

    assertNoSaveReachedVcs();
  }

  @Test
  void unknownSpecSource_returns404() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);

    mvc.perform(
            get("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", UNKNOWN_SOURCE_ID)
                .with(signedInAs(octo)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("spec source not found"));

    mvc.perform(
            put("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", UNKNOWN_SOURCE_ID)
                .with(csrf())
                .with(signedInAs(octo))
                .contentType("application/json")
                .content(saveBody(EDITED, GitBlob.sha(SPEC), null, false)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));

    assertNoSaveReachedVcs();
  }

  @Test
  void foreignSpecSource_returns404_sameAsUnknown() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project mine = project(acme, octo, "acme/api", SPEC_PATH);
    vcs.createRepo("acme", "other", false);
    vcs.putFile("acme/other", SPEC_PATH, SPEC, null, "add spec", "main");
    Project other = project(acme, octo, "acme/other", SPEC_PATH);
    SpecSource foreign = repoSource(other, "billing", BILLING_PATH);

    String unknownBody =
        mvc.perform(
                get("/api/v1/projects/{id}/spec", mine.getId())
                    .param("specSource", UNKNOWN_SOURCE_ID)
                    .with(signedInAs(octo)))
            .andExpect(status().isNotFound())
            .andReturn()
            .getResponse()
            .getContentAsString();
    MvcResult foreignResult =
        mvc.perform(
                get("/api/v1/projects/{id}/spec", mine.getId())
                    .param("specSource", foreign.getId())
                    .with(signedInAs(octo)))
            .andExpect(status().isNotFound())
            .andReturn();

    assertThat(foreignResult.getResponse().getContentAsString()).isEqualTo(unknownBody);
    assertThat(vcs.calls("getFile")).isEmpty();
  }

  @Test
  void snapshots_listOnlyThatSourcesSnapshots() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);
    SpecSnapshot inDefault = snapshot(project, defaultSource(project), SPEC);
    SpecSnapshot inBilling = snapshot(project, billing, BILLING);

    mvc.perform(
            get("/api/v1/projects/{id}/spec/snapshots", project.getId())
                .param("specSource", billing.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(inBilling.getId()));

    mvc.perform(get("/api/v1/projects/{id}/spec/snapshots", project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(inDefault.getId()));
  }

  @Test
  void snapshots_unknownOrForeignSpecSource_returns404() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project mine = project(acme, octo, "acme/api", SPEC_PATH);
    Project other = project(acme, octo, "acme/other", SPEC_PATH);
    SpecSource foreign = repoSource(other, "billing", BILLING_PATH);

    for (String specSource : List.of(UNKNOWN_SOURCE_ID, foreign.getId())) {
      mvc.perform(
              get("/api/v1/projects/{id}/spec/snapshots", mine.getId())
                  .param("specSource", specSource)
                  .with(signedInAs(octo)))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"))
          .andExpect(jsonPath("$.detail").value("spec source not found"));
    }
  }

  @Test
  void diff_acrossSources_returns404() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);
    SpecSnapshot fromDefault = snapshot(project, defaultSource(project), pathSpec("listPets"));
    SpecSnapshot toBilling = snapshot(project, billing, pathSpec("listInvoices"));

    mvc.perform(
            get("/api/v1/projects/{id}/spec/diff", project.getId())
                .param("from", fromDefault.getId())
                .param("to", toBilling.getId())
                .param("specSource", billing.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("snapshot not found"));

    mvc.perform(
            get("/api/v1/projects/{id}/spec/diff", project.getId())
                .param("from", fromDefault.getId())
                .param("to", toBilling.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("snapshot not found"));
  }

  @Test
  void diff_withinSource_returnsDiff() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);
    SpecSnapshot before = snapshot(project, billing, pathSpec("listInvoices"));
    SpecSnapshot after = snapshot(project, billing, pathSpec("listAllInvoices"));

    var expected =
        new SpecDiffer()
            .diff(
                PARSER.parse(pathSpec("listInvoices")).model(),
                PARSER.parse(pathSpec("listAllInvoices")).model());

    mvc.perform(
            get("/api/v1/projects/{id}/spec/diff", project.getId())
                .param("from", before.getId())
                .param("to", after.getId())
                .param("specSource", billing.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.added[0].operationId").value("listAllInvoices"))
        .andExpect(jsonPath("$.removed[0].operationId").value("listInvoices"))
        .andExpect(content().json(JSON.writeValueAsString(expected), true));
  }

  @Test
  void viewerRole_getSpec_ok_putSpec_403() throws Exception {
    Organization acme = org("acme");
    User viewer = user(1, "viewer");
    member(acme, viewer, VIEWER);
    Project project = project(acme, viewer, "acme/api", SPEC_PATH);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);

    mvc.perform(
            get("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", billing.getId())
                .with(signedInAs(viewer)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content").value(BILLING));

    mvc.perform(
            put("/api/v1/projects/{id}/spec", project.getId())
                .param("specSource", billing.getId())
                .with(csrf())
                .with(signedInAs(viewer))
                .contentType("application/json")
                .content(saveBody(EDITED, GitBlob.sha(BILLING), null, false)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    assertNoSaveReachedVcs();
  }

  @Test
  void startRun_withoutSpecSourceId_recordsDefaultSource() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    config(project, octo);
    SpecSource defaultSource = defaultSource(project);

    String runId = startRun(project, octo, "{\"dryRun\":false}");

    assertThat(generationRuns.findById(runId))
        .hasValueSatisfying(
            run -> assertThat(run.getSpecSourceId()).isEqualTo(defaultSource.getId()));
    assertThat(rabbit.receiveAndConvert(Queues.JOBS_QUEUE, 2000))
        .isEqualTo(new GenerationJob(runId, 0, defaultSource.getId()));
  }

  @Test
  void startRun_withSpecSourceId_recordsThatSource() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    config(project, octo);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);

    String runId = startRun(project, octo, startBody(billing));

    assertThat(generationRuns.findById(runId))
        .hasValueSatisfying(run -> assertThat(run.getSpecSourceId()).isEqualTo(billing.getId()));
    assertThat(rabbit.receiveAndConvert(Queues.JOBS_QUEUE, 2000))
        .isEqualTo(new GenerationJob(runId, 0, billing.getId()));
  }

  @Test
  void startRun_withUnknownOrForeignSpecSource_returns404AndQueuesNothing() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project mine = project(acme, octo, "acme/api", SPEC_PATH);
    config(mine, octo);
    Project other = project(acme, octo, "acme/other", SPEC_PATH);
    config(other, octo);
    SpecSource foreign = repoSource(other, "billing", BILLING_PATH);

    for (String specSourceId : List.of(UNKNOWN_SOURCE_ID, foreign.getId())) {
      mvc.perform(
              post("/api/v1/projects/{id}/runs", mine.getId())
                  .with(csrf())
                  .with(signedInAs(octo))
                  .contentType("application/json")
                  .content(
                      JSON.writeValueAsString(
                          Map.of("dryRun", false, "specSourceId", specSourceId))))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"))
          .andExpect(jsonPath("$.detail").value("spec source not found"));
    }

    assertThat(generationRuns.findAll()).isEmpty();
    assertThat(rabbit.receiveAndConvert(Queues.JOBS_QUEUE, 1000)).isNull();
  }

  @Test
  void runsList_withSpecSource_filtersBySource() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    config(project, octo);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);
    GenerationRun inDefault1 = run(project, defaultSource(project), QUEUED, MANUAL, T1);
    GenerationRun inDefault2 = run(project, defaultSource(project), QUEUED, MANUAL, T2);
    GenerationRun inBilling = run(project, billing, QUEUED, MANUAL, T2);

    mvc.perform(
            get("/api/v1/projects/{id}/runs", project.getId())
                .param("specSource", billing.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].id").value(inBilling.getId()));

    mvc.perform(get("/api/v1/projects/{id}/runs", project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(2))
        .andExpect(
            jsonPath("$.items[*].id")
                .value(containsInAnyOrder(inDefault1.getId(), inDefault2.getId())));
  }

  @Test
  void runsList_withSpecSource_followsCursorWithinSource() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    config(project, octo);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);
    GenerationRun inDefault = run(project, defaultSource(project), QUEUED, MANUAL, T2);
    GenerationRun billing1 = run(project, billing, QUEUED, MANUAL, T1);
    // Two billing runs share T2 with the default run, so the cursor's id tie-break is exercised.
    GenerationRun billing2 = run(project, billing, QUEUED, MANUAL, T2);
    GenerationRun billing3 = run(project, billing, QUEUED, MANUAL, T2);

    String first =
        mvc.perform(
                get("/api/v1/projects/{id}/runs", project.getId())
                    .param("specSource", billing.getId())
                    .param("limit", "2")
                    .with(signedInAs(octo)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.nextCursor").isString())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String cursor = JsonPath.read(first, "$.nextCursor");

    String second =
        mvc.perform(
                get("/api/v1/projects/{id}/runs", project.getId())
                    .param("specSource", billing.getId())
                    .param("limit", "2")
                    .param("cursor", cursor)
                    .with(signedInAs(octo)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.nextCursor").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();

    List<String> billingIds = List.of(billing1.getId(), billing2.getId(), billing3.getId());
    List<String> firstIds = JsonPath.read(first, "$.items[*].id");
    List<String> secondIds = JsonPath.read(second, "$.items[*].id");
    assertThat(firstIds).hasSize(2).isSubsetOf(billingIds);
    assertThat(secondIds)
        .hasSize(1)
        .isSubsetOf(billingIds)
        .doesNotContainAnyElementsOf(firstIds)
        .doesNotContain(inDefault.getId());
  }

  @Test
  void runsList_unknownOrForeignSpecSource_returns404() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project mine = project(acme, octo, "acme/api", SPEC_PATH);
    config(mine, octo);
    Project other = project(acme, octo, "acme/other", SPEC_PATH);
    SpecSource foreign = repoSource(other, "billing", BILLING_PATH);

    for (String specSource : List.of(UNKNOWN_SOURCE_ID, foreign.getId())) {
      mvc.perform(
              get("/api/v1/projects/{id}/runs", mine.getId())
                  .param("specSource", specSource)
                  .with(signedInAs(octo)))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"))
          .andExpect(jsonPath("$.detail").value("spec source not found"));
    }
  }

  @Test
  void versions_withSpecSource_filtersBySource() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    config(project, octo);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);
    // The same version string may be released by two sources.
    release(project, defaultSource(project), "1.0.0", T1);
    release(project, billing, "1.0.0", T1);
    release(project, billing, "2.0.0", T2);

    mvc.perform(
            get("/api/v1/projects/{id}/versions", project.getId())
                .param("specSource", billing.getId())
                .with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].version").value("2.0.0"))
        .andExpect(jsonPath("$[1].version").value("1.0.0"));

    mvc.perform(get("/api/v1/projects/{id}/versions", project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].version").value("1.0.0"));
  }

  @Test
  void versions_unknownOrForeignSpecSource_returns404() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project mine = project(acme, octo, "acme/api", SPEC_PATH);
    Project other = project(acme, octo, "acme/other", SPEC_PATH);
    SpecSource foreign = repoSource(other, "billing", BILLING_PATH);

    for (String specSource : List.of(UNKNOWN_SOURCE_ID, foreign.getId())) {
      mvc.perform(
              get("/api/v1/projects/{id}/versions", mine.getId())
                  .param("specSource", specSource)
                  .with(signedInAs(octo)))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"))
          .andExpect(jsonPath("$.detail").value("spec source not found"));
    }
  }

  @Test
  void rerun_keepsParentSource() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    config(project, octo);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);
    GenerationRun parent = run(project, billing, SUCCESS, MANUAL, T1);

    String body =
        mvc.perform(
                post("/api/v1/runs/{runId}/rerun", parent.getId())
                    .with(csrf())
                    .with(signedInAs(octo)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.trigger").value("RERUN"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    String rerunId = JsonPath.read(body, "$.id");
    assertThat(generationRuns.findById(rerunId))
        .hasValueSatisfying(run -> {
          assertThat(run.getSpecSourceId()).isEqualTo(billing.getId());
          assertThat(run.getTrigger()).isEqualTo(RERUN);
        });
    assertThat(rabbit.receiveAndConvert(Queues.JOBS_QUEUE, 2000))
        .isEqualTo(new GenerationJob(rerunId, 0, billing.getId()));
  }

  @Test
  void approvalDecision_requeuesWithRunsOwnSource() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    config(project, octo);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);
    GenerationRun run = run(project, billing, AWAITING_APPROVAL, MANUAL, T1);
    approvals.saveAndFlush(new RunApproval(null, run.getId(), T1));

    mvc.perform(
            post("/api/v1/runs/{runId}/approval", run.getId())
                .with(csrf())
                .with(signedInAs(octo))
                .contentType("application/json")
                .content("{\"decision\":\"APPROVED\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("QUEUED"));

    assertThat(rabbit.receiveAndConvert(Queues.JOBS_QUEUE, 2000))
        .isEqualTo(new GenerationJob(run.getId(), 0, billing.getId()));
  }

  @Test
  void saveAndGenerate_onNonDefaultSource_startsRunOnThatSource() throws Exception {
    Organization acme = org("acme");
    User octo = user(1, "octo");
    member(acme, octo, Role.ADMIN);
    Project project = project(acme, octo, "acme/api", SPEC_PATH);
    config(project, octo);
    SpecSource billing = repoSource(project, "billing", BILLING_PATH);

    String body =
        mvc.perform(
                put("/api/v1/projects/{id}/spec", project.getId())
                    .param("specSource", billing.getId())
                    .with(csrf())
                    .with(signedInAs(octo))
                    .contentType("application/json")
                    .content(saveBody(EDITED, GitBlob.sha(BILLING), null, true)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.runError").value(nullValue()))
            .andReturn()
            .getResponse()
            .getContentAsString();

    String runId = JsonPath.read(body, "$.runId");
    assertThat(generationRuns.findById(runId))
        .hasValueSatisfying(run -> assertThat(run.getSpecSourceId()).isEqualTo(billing.getId()));
    assertThat(rabbit.receiveAndConvert(Queues.JOBS_QUEUE, 2000))
        .isEqualTo(new GenerationJob(runId, 0, billing.getId()));
  }

  /** Only the fixture writes from {@link #resetData()} have reached the VCS, so no save did. */
  private void assertNoSaveReachedVcs() {
    assertThat(vcs.calls("putFile")).hasSize(2);
  }

  /** Starts a manual run as {@code caller} and returns its id. */
  private String startRun(Project project, User caller, String body) throws Exception {
    String json =
        mvc.perform(
                post("/api/v1/projects/{id}/runs", project.getId())
                    .with(csrf())
                    .with(signedInAs(caller))
                    .contentType("application/json")
                    .content(body))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(json, "$.id");
  }

  private static String startBody(SpecSource source) {
    return JSON.writeValueAsString(Map.of("dryRun", false, "specSourceId", source.getId()));
  }

  private ProjectConfig config(Project project, User user) {
    return configs.save(
        new ProjectConfig(null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, user.getId()));
  }

  /** A run of {@code source}, created at {@code createdAt}, in {@code status}. */
  private GenerationRun run(
      Project project, SpecSource source, RunStatus status, RunTrigger trigger, Instant createdAt) {
    ProjectConfig config = configs.findLatest(project.getId()).orElseThrow();
    GenerationRun run =
        new GenerationRun(null, project.getId(), config.getId(), trigger, false, createdAt);
    run.setSpecSourceId(source.getId());
    run.setStatus(status);
    return generationRuns.saveAndFlush(run);
  }

  /** A release of {@code version} from {@code source}, made by a new run of that source. */
  private void release(Project project, SpecSource source, String version, Instant at) {
    GenerationRun run = run(project, source, SUCCESS, MANUAL, at);
    SdkVersion release =
        new SdkVersion(null, project.getId(), version, run.getId(), ChangeType.MINOR, "", at);
    release.setSpecSourceId(source.getId());
    sdkVersions.saveAndFlush(release);
  }

  private SpecSource repoSource(Project project, String slug, String specPath) {
    return sources.save(
        new SpecSource(
            null, project.getId(), slug, slug, SpecSourceKind.REPO_FILE, specPath, null));
  }

  private SpecSource defaultSource(Project project) {
    return sources.findDefault(project.getId()).orElseThrow();
  }

  private SpecSource urlSource(Project project, String slug, String url) {
    return sources.save(
        new SpecSource(null, project.getId(), slug, slug, SpecSourceKind.URL, null, url));
  }

  /**
   * Saves a snapshot of {@code content} for {@code source}, parsed the way the worker parses it.
   */
  private SpecSnapshot snapshot(Project project, SpecSource source, String content) {
    ParseResult parsed = PARSER.parse(content);
    assertThat(parsed.model()).as("snapshot content must parse").isNotNull();
    SpecSnapshot snapshot =
        new SpecSnapshot(
            null,
            project.getId(),
            GitBlob.sha(content),
            content,
            ApiModelJson.toJson(parsed.model()),
            parsed.infoVersion());
    snapshot.setSpecSourceId(source.getId());
    return snapshots.save(snapshot);
  }

  /** A spec with one operation, so two of them differ by operationId. */
  private static String pathSpec(String operationId) {
    return """
    openapi: 3.1.0
    info:
      title: Billing
      version: 4.0.0
    paths:
      /invoices:
        get:
          operationId: %s
          responses:
            '200':
              description: ok
    """
        .formatted(operationId);
  }

  private static String saveBody(String content, String sha, String message, boolean generate) {
    return JSON.writeValueAsString(new SaveSpecRequest(content, sha, message, generate));
  }

  private Project project(Organization org, User user, String repo, String specPath) {
    return projects.save(
        new Project(null, org.getId(), repo, specPath, "main", OutputMode.APPEND, user.getId()));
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
