package dev.emitkit.api.projects;

import static dev.emitkit.common.flags.FeatureFlag.MULTI_SPEC;
import static dev.emitkit.common.flags.FeatureFlag.SPEC_URL;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunLog;
import dev.emitkit.domain.GenerationRunLogRepository;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.LintResult;
import dev.emitkit.domain.LintResultRepository;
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
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.RunApproval;
import dev.emitkit.domain.RunApprovalRepository;
import dev.emitkit.domain.RunArtifact;
import dev.emitkit.domain.RunArtifactRepository;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.Severity;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.storage.ArtifactStorage;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * SRC-02 (task 1): listing and creating a project's spec sources. Runs against Postgres and Redis.
 * The dev-profile case is in {@link SRC02SpecSourcesDevProfileIT}.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
@ExtendWith(OutputCaptureExtension.class)
class SRC02SpecSourcesIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String SOURCES = "/api/v1/projects/{id}/spec-sources";
  private static final String SOURCE = "/api/v1/spec-sources/{sid}";
  private static final Instant BASE = Instant.parse("2026-03-01T10:00:00Z");
  private static final String REST_ROUTE = "specs/billing.yaml";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private SecretCipher cipher;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private OAuthAccountRepository oauth;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @MockitoSpyBean private SpecSourceRepository sources;
  @MockitoBean private ArtifactStorage storage;
  @Autowired private GenerationRunRepository generationRuns;
  @Autowired private GenerationRunLogRepository logs;
  @Autowired private LintResultRepository lintResults;
  @Autowired private SdkVersionRepository sdkVersions;
  @Autowired private SpecSnapshotRepository snapshots;
  @Autowired private RunApprovalRepository approvals;
  @Autowired private RunArtifactRepository artifacts;

  private User octo;
  private Organization acme;
  private Project project;
  private ProjectConfig config;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(MULTI_SPEC, true);
    flags.set(SPEC_URL, true);
    logs.deleteAll();
    lintResults.deleteAll();
    sdkVersions.deleteAllInBatch();
    generationRuns.deleteAllInBatch();
    configs.deleteAll();
    jdbc.sql("delete from projects").update();
    orgMembers.deleteAll();
    organizations.deleteAll();
    oauth.deleteAll();
    users.deleteAll();

    octo = users.save(new User(null, 1L, "octo", null, null, "https://avatars.example.com/u/1"));
    acme =
        organizations.save(new Organization(null, null, "vcs-acme", "acme", "acme", false, null));
    orgMembers.save(new OrgMember(acme.getId(), octo.getId(), ADMIN, RoleSource.SYNC));
    project = newProject("acme/api");
    config = configs.save(DefaultConfig.version1(project.getId(), octo.getId()));
  }

  /** Child rows of runs and snapshots are not cleared by the repositories in setUp. */
  @AfterEach
  void clearRunData() {
    for (String table :
        List.of(
            "generation_run_steps",
            "run_approvals",
            "run_artifacts",
            "lint_results",
            "generation_run_logs",
            "sdk_versions",
            "generation_runs",
            "spec_snapshots")) {
      jdbc.sql("delete from " + table).update();
    }
  }

  @Test
  void list_defaultSourceFirst_withLastFetchNull() throws Exception {
    sources.save(billing(project.getId()));

    mvc.perform(get(SOURCES, project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].slug").value("default"))
        .andExpect(jsonPath("$[0].isDefault").value(true))
        .andExpect(jsonPath("$[0].lastFetch").value(nullValue()))
        .andExpect(jsonPath("$[1].slug").value("billing"))
        .andExpect(jsonPath("$[1].isDefault").value(false))
        .andExpect(jsonPath("$[1].lastFetch").value(nullValue()));
  }

  @Test
  void list_lastFetchIsNewestRunOfThatSource() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    run(billing, RunStatus.SUCCESS, BASE);
    GenerationRun newest = run(billing, RunStatus.FAILED, BASE.plusSeconds(60));
    run(
        sources.findDefault(project.getId()).orElseThrow(),
        RunStatus.SUCCESS,
        BASE.plusSeconds(90));

    mvc.perform(get(SOURCES, project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[1].lastFetch.status").value("FAILED"))
        .andExpect(jsonPath("$[1].lastFetch.at").value(BASE.plusSeconds(60).toString()))
        .andExpect(jsonPath("$[1].lastFetch.runId").value(newest.getId()));
  }

  @Test
  void listSources_flagOff_returnsDefaultSourceOnly() throws Exception {
    sources.save(billing(project.getId()));
    flags.set(MULTI_SPEC, false);

    mvc.perform(get(SOURCES, project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].slug").value("default"));

    flags.set(MULTI_SPEC, true);
    mvc.perform(get(SOURCES, project.getId()).with(signedInAs(octo)))
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].slug").value("default"));

    flags.allowOrgs(MULTI_SPEC, acme.getId());
    mvc.perform(get(SOURCES, project.getId()).with(signedInAs(octo)))
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].slug").value("default"));
  }

  @Test
  void create_restSource_returns201AndKeepsSlug() throws Exception {
    create(
            octo,
            Map.of(
                "name", "Billing API",
                "slug", "billing",
                "kind", "REPO_FILE",
                "specPath", REST_ROUTE))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.slug").value("billing"))
        .andExpect(jsonPath("$.isDefault").value(false))
        .andExpect(jsonPath("$.specPath").value(REST_ROUTE));
  }

  @Test
  void create_urlSource_storesHeaderEncryptedAndReturnsFlagOnly() throws Exception {
    String header = "Authorization: Bearer t0k";

    String text =
        create(octo, urlSource("ext", "https://example.com/a.yaml", header))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.urlAuthHeaderSet").value(true))
            .andExpect(jsonPath("$.urlAuthHeader").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(text).doesNotContain("t0k");
    String id = JsonPath.read(text, "$.id");
    String stored = sources.findById(id).orElseThrow().getUrlAuthHeaderEnc();
    assertThat(stored).isNotNull().isNotEqualTo(header);
    assertThat(cipher.decrypt(stored, new SecretContext("spec_sources", "url_auth_header_enc", id)))
        .isEqualTo(header);
  }

  @Test
  void create_urlAuthHeader_badFormats_return400(CapturedOutput output) throws Exception {
    List<String> headers =
        List.of(
            "Bearer t0k",
            "Authorization:",
            "Authorization:    ",
            "Authorization: caf\u00e9",
            "Authorization: a\u007fb",
            "Authorization: a\r\nHost: x",
            "Host: evil",
            "Bad Name: x",
            "Authorization: " + "a".repeat(1100));

    for (String header : headers) {
      create(octo, urlSource("ext", "https://example.com/a.yaml", header))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
          .andExpect(result ->
              assertThat(result.getResponse().getContentAsString()).doesNotContain(header));
    }

    assertThat(output.getAll()).doesNotContain("t0k", "Host: x", "Host: evil", "Bad Name");
    assertThat(sources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId())).hasSize(1);
  }

  @Test
  void create_urlWithUserInfo_orNoHost_returns400() throws Exception {
    for (String url : List.of("https://u:p@example.com/a", "https:///a", "ftp://x/a")) {
      create(octo, urlSource("ext", url, null))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
  }

  @Test
  void create_httpUrl_outsideDevProfile_returns400() throws Exception {
    create(octo, urlSource("ext", "http://example.com/a.yaml", null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void create_slugDefault_returns400() throws Exception {
    create(
            octo,
            Map.of("name", "Again", "slug", "default", "kind", "REPO_FILE", "specPath", REST_ROUTE))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void create_duplicateSlug_returns409() throws Exception {
    sources.save(billing(project.getId()));

    create(
            octo,
            Map.of(
                "name",
                "Billing again",
                "slug",
                "billing",
                "kind",
                "REPO_FILE",
                "specPath",
                REST_ROUTE))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"));
  }

  @Test
  void create_packageSuffix_isStoredAndReturned() throws Exception {
    String text =
        create(
                octo,
                fields(
                    "name", "Billing API",
                    "slug", "billing",
                    "kind", "REPO_FILE",
                    "specPath", REST_ROUTE,
                    "packageSuffix", "billing-v2"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.packageSuffix").value("billing-v2"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    String id = JsonPath.read(text, "$.id");
    assertThat(sources.findById(id).orElseThrow().getPackageSuffix()).isEqualTo("billing-v2");
  }

  @ParameterizedTest
  @MethodSource("invalidBodies")
  void create_invalidFields_return400(Map<String, String> body) throws Exception {
    create(octo, body)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(sources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId())).hasSize(1);
  }

  /** A concurrent create wins the slug after the pre-check: the unique key still gives 409. */
  @Test
  void create_slugRace_returns409() throws Exception {
    sources.save(billing(project.getId()));
    doReturn(Optional.empty()).when(sources).findByProjectIdAndSlug(project.getId(), "billing");

    create(
            octo,
            Map.of(
                "name",
                "Billing again",
                "slug",
                "billing",
                "kind",
                "REPO_FILE",
                "specPath",
                REST_ROUTE))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"));
    // The pre-check was stubbed to miss, so the 409 must come from the insert.
    verify(sources).saveAndFlush(any());
  }

  /** A violation other than the slug key is not a slug conflict, so it is not answered as one. */
  @Test
  void create_otherIntegrityViolation_isNotReportedAsSlugConflict() throws Exception {
    doThrow(
            new DataIntegrityViolationException(
                "violates foreign key spec_sources_project_id_fkey"))
        .when(sources)
        .saveAndFlush(any());

    create(
            octo,
            Map.of(
                "name",
                "Billing API",
                "slug",
                "billing",
                "kind",
                "REPO_FILE",
                "specPath",
                REST_ROUTE))
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.code").value("INTERNAL"));
  }

  @Test
  void create_restWithoutSpecPath_returns400() throws Exception {
    create(octo, Map.of("name", "Billing API", "slug", "billing", "kind", "REPO_FILE"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void create_urlWithSpecPath_returns400() throws Exception {
    create(
            octo,
            Map.of(
                "name", "Ext",
                "slug", "ext",
                "kind", "URL",
                "url", "https://example.com/a.yaml",
                "specPath", REST_ROUTE))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void create_viewerRole_returns403() throws Exception {
    User viewer =
        users.save(new User(null, 2L, "viewer", null, null, "https://avatars.example.com/u/2"));
    orgMembers.save(new OrgMember(acme.getId(), viewer.getId(), VIEWER, RoleSource.SYNC));

    create(
            viewer,
            Map.of(
                "name",
                "Billing API",
                "slug",
                "billing",
                "kind",
                "REPO_FILE",
                "specPath",
                REST_ROUTE))
        .andExpect(status().isForbidden());
  }

  @Test
  void multiSpecFlagOff_writesAndUsageReturn404() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    flags.set(MULTI_SPEC, false);

    create(
            octo,
            Map.of(
                "name",
                "Billing API",
                "slug",
                "billing",
                "kind",
                "REPO_FILE",
                "specPath",
                REST_ROUTE))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("project not found"));
    patchSource(octo, billing.getId(), fields("name", "Renamed"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    deleteSource(octo, billing.getId(), true)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    usage(octo, billing.getId())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    assertThat(sources.findById(billing.getId()).orElseThrow().getName()).isEqualTo("Billing API");
    assertThat(sources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId())).hasSize(2);
  }

  @Test
  void create_urlKindWithSpecUrlFlagOff_returns404() throws Exception {
    flags.set(SPEC_URL, false);

    create(octo, urlSource("ext", "https://example.com/a.yaml", null))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("project not found"));
    assertThat(sources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId())).hasSize(1);
  }

  @Test
  void patch_renamesAndSetsPackageSuffix() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));

    patchSource(octo, billing.getId(), fields("name", "Billing v2", "packageSuffix", "billing-v2"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Billing v2"))
        .andExpect(jsonPath("$.packageSuffix").value("billing-v2"));
    SpecSource stored = sources.findById(billing.getId()).orElseThrow();
    assertThat(stored.getName()).isEqualTo("Billing v2");
    assertThat(stored.getPackageSuffix()).isEqualTo("billing-v2");

    // An empty suffix clears it, as an empty header clears urlAuthHeader.
    patchSource(octo, billing.getId(), fields("packageSuffix", ""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.packageSuffix").value(nullValue()));
    assertThat(sources.findById(billing.getId()).orElseThrow().getPackageSuffix()).isNull();
  }

  @Test
  void patch_slugInBody_returns400() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));

    for (Map<String, String> body : List.of(fields("slug", "renamed"), fields("kind", "URL"))) {
      patchSource(octo, billing.getId(), body)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(sources.findById(billing.getId()).orElseThrow().getSlug()).isEqualTo("billing");
  }

  @Test
  void patch_urlAuthHeaderEmptyString_clearsHeader() throws Exception {
    SpecSource ext = storedUrlSource("ext", "Authorization: t0k");

    patchSource(octo, ext.getId(), fields("urlAuthHeader", ""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.urlAuthHeaderSet").value(false));
    assertThat(sources.findById(ext.getId()).orElseThrow().getUrlAuthHeaderEnc()).isNull();
  }

  @Test
  void patch_urlAuthHeaderAbsent_keepsHeader() throws Exception {
    assertHeaderKeptBy(fields("name", "Renamed"));
  }

  @Test
  void patch_urlAuthHeaderNull_keepsHeader() throws Exception {
    assertHeaderKeptBy(fields("urlAuthHeader", null));
  }

  @Test
  void patch_urlAuthHeaderNewValue_replacesAndReEncryptsUnderSameRowId() throws Exception {
    SpecSource ext = storedUrlSource("ext", "Authorization: t0k");
    String before = sources.findById(ext.getId()).orElseThrow().getUrlAuthHeaderEnc();

    String text =
        patchSource(octo, ext.getId(), fields("urlAuthHeader", "X-Api-Key: n3w"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(ext.getId()))
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(text).doesNotContain("n3w");
    String after = sources.findById(ext.getId()).orElseThrow().getUrlAuthHeaderEnc();
    assertThat(after).isNotEqualTo(before);
    assertThat(cipher.decrypt(after, headerContext(ext.getId()))).isEqualTo("X-Api-Key: n3w");
  }

  @Test
  void patch_specPathOnUrlSource_returns400() throws Exception {
    SpecSource ext = storedUrlSource("ext", null);

    patchSource(octo, ext.getId(), fields("specPath", REST_ROUTE))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void patch_urlKindWithSpecUrlFlagOff_returns404() throws Exception {
    SpecSource ext = storedUrlSource("ext", null);
    flags.set(SPEC_URL, false);

    patchSource(octo, ext.getId(), fields("name", "Renamed"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("spec source not found"));
    assertThat(sources.findById(ext.getId()).orElseThrow().getName()).isEqualTo("External");
  }

  @ParameterizedTest
  @MethodSource("invalidRepoFilePatches")
  void patch_invalidRepoFileFields_return400(Map<String, String> body) throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));

    patchSource(octo, billing.getId(), body)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(sources.findById(billing.getId()).orElseThrow().getName()).isEqualTo("Billing API");
  }

  /** The URL-only rules, checked on one URL source; the secret never comes back in a 400. */
  @Test
  void patch_invalidUrlFields_return400AndNeverEchoTheSecret(CapturedOutput output)
      throws Exception {
    SpecSource ext = storedUrlSource("ext", null);

    for (Map<String, String> body :
        List.of(
            fields("url", "https://u:p@example.com/a.yaml"),
            fields("url", "http://example.com/a.yaml"),
            fields("urlAuthHeader", "Bearer t0k"))) {
      patchSource(octo, ext.getId(), body)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
          .andExpect(result ->
              assertThat(result.getResponse().getContentAsString()).doesNotContain("t0k"));
    }
    assertThat(output.getAll()).doesNotContain("t0k");
    assertThat(sources.findById(ext.getId()).orElseThrow().getUrl())
        .isEqualTo("https://example.com/a.yaml");
  }

  @Test
  void delete_defaultSource_returns409() throws Exception {
    SpecSource defaultSource = sources.findDefault(project.getId()).orElseThrow();

    deleteSource(octo, defaultSource.getId(), true)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.detail").value("the default spec source cannot be removed"));
    assertThat(sources.findById(defaultSource.getId())).isPresent();
  }

  @Test
  void delete_withoutConfirm_returns409WithCounts() throws Exception {
    SpecSource ext = storedUrlSource("ext", null);
    GenerationRun first = run(ext, RunStatus.SUCCESS, BASE);
    release(ext, first, "1.0.0");

    deleteSource(octo, ext.getId(), false)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.runs").value(1))
        .andExpect(jsonPath("$.versions").value(1));
    assertThat(sources.findById(ext.getId())).isPresent();
    assertThat(generationRuns.findById(first.getId())).isPresent();
    assertThat(sdkVersions.findBySpecSourceIdOrderByCreatedAtDesc(ext.getId())).hasSize(1);
  }

  @Test
  void delete_withConfirm_removesRunsVersionsSnapshotsAndSource() throws Exception {
    SpecSource ext = storedUrlSource("ext", null);
    GenerationRun extRun = run(ext, RunStatus.SUCCESS, BASE);
    release(ext, extRun, "1.0.0");
    SpecSnapshot snapshot = snapshotOf(ext, "hash-ext");
    extRun.setSpecSnapshotId(snapshot.getId());
    generationRuns.save(extRun);
    GenerationRun defaultRun =
        run(sources.findDefault(project.getId()).orElseThrow(), RunStatus.SUCCESS, BASE);

    deleteSource(octo, ext.getId(), true).andExpect(status().isNoContent());

    assertThat(sources.findById(ext.getId())).isEmpty();
    assertThat(generationRuns.findById(extRun.getId())).isEmpty();
    assertThat(sdkVersions.findBySpecSourceIdOrderByCreatedAtDesc(ext.getId())).isEmpty();
    assertThat(snapshots.findById(snapshot.getId())).isEmpty();
    assertThat(sources.findDefault(project.getId())).isPresent();
    assertThat(generationRuns.findById(defaultRun.getId())).isPresent();
  }

  @Test
  void usage_returnsCounts() throws Exception {
    SpecSource ext = storedUrlSource("ext", null);
    GenerationRun first = run(ext, RunStatus.SUCCESS, BASE);
    release(ext, first, "1.0.0");
    run(ext, RunStatus.FAILED, BASE.plusSeconds(60));
    run(sources.findDefault(project.getId()).orElseThrow(), RunStatus.SUCCESS, BASE);

    usage(octo, ext.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.runs").value(2))
        .andExpect(jsonPath("$.versions").value(1));
  }

  /** A source of a project in another org, which the caller is not a member of. */
  @Test
  void foreignSource_returns404() throws Exception {
    Organization other =
        organizations.save(
            new Organization(null, null, "vcs-other", "other", "other", false, null));
    Project foreign =
        projects.save(
            new Project(
                null,
                other.getId(),
                "other/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                octo.getId()));
    String sid = sources.findDefault(foreign.getId()).orElseThrow().getId();

    for (ResultActions attempt :
        List.of(
            patchSource(octo, sid, fields("name", "Hijacked")),
            deleteSource(octo, sid, true),
            usage(octo, sid))) {
      attempt
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.detail").value("spec source not found"));
    }
    assertThat(sources.findById(sid)).isPresent();
  }

  @Test
  void delete_removesLogsArtifactsApprovalsLintOfItsRuns() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    GenerationRun billingRun = run(billing, RunStatus.SUCCESS, BASE);
    String runId = billingRun.getId();
    logs.save(new GenerationRunLog(runId, 1, BASE, "INFO", StepName.FETCH_SPEC, "line"));
    lintResults.save(new LintResult(null, runId, "rule-x", Severity.WARNING, "$.info", "msg"));
    approvals.save(new RunApproval(null, runId, BASE));
    artifacts.save(new RunArtifact(null, runId, "artifacts/billing.zip", 10, 1, List.of(), BASE));
    jdbc.sql(
            "insert into generation_run_steps (run_id, step, status, started_at)"
                + " values (:run, 'FETCH_SPEC', 'SUCCESS', now())")
        .param("run", runId)
        .update();
    List<String> children =
        List.of(
            "generation_run_logs",
            "lint_results",
            "run_approvals",
            "run_artifacts",
            "generation_run_steps");
    children.forEach(table -> assertThat(rowsOf(table, runId)).isEqualTo(1));

    deleteSource(octo, billing.getId(), true).andExpect(status().isNoContent());

    children.forEach(table -> assertThat(rowsOf(table, runId)).isZero());
    assertThat(generationRuns.findById(runId)).isEmpty();
  }

  @Test
  void delete_rerunParentInsideSource_noForeignKeyError() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    GenerationRun parent = run(billing, RunStatus.SUCCESS, BASE);
    GenerationRun rerun = run(billing, RunStatus.SUCCESS, BASE.plusSeconds(60));
    rerun.setParentRunId(parent.getId());
    generationRuns.save(rerun);

    deleteSource(octo, billing.getId(), true).andExpect(status().isNoContent());

    assertThat(generationRuns.findAllById(List.of(parent.getId(), rerun.getId()))).isEmpty();
  }

  @Test
  void delete_runOfOtherSourceWithParentInDeletedSource_parentNulled() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    GenerationRun parent = run(billing, RunStatus.SUCCESS, BASE);
    GenerationRun rerun =
        run(
            sources.findDefault(project.getId()).orElseThrow(),
            RunStatus.SUCCESS,
            BASE.plusSeconds(60));
    rerun.setParentRunId(parent.getId());
    generationRuns.save(rerun);

    deleteSource(octo, billing.getId(), true).andExpect(status().isNoContent());

    GenerationRun survivor = generationRuns.findById(rerun.getId()).orElseThrow();
    assertThat(survivor.getParentRunId()).isNull();
  }

  @Test
  void delete_secondRequestAfterFirst_returns404() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));

    deleteSource(octo, billing.getId(), true).andExpect(status().isNoContent());
    deleteSource(octo, billing.getId(), true)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("spec source not found"));
  }

  @Test
  void delete_viewerRole_returns403() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    User viewer =
        users.save(new User(null, 2L, "viewer", null, null, "https://avatars.example.com/u/2"));
    orgMembers.save(new OrgMember(acme.getId(), viewer.getId(), VIEWER, RoleSource.SYNC));

    deleteSource(viewer, billing.getId(), true).andExpect(status().isForbidden());
    assertThat(sources.findById(billing.getId())).isPresent();
  }

  @ParameterizedTest
  @EnumSource(
      value = RunStatus.class,
      names = {"QUEUED", "RUNNING", "AWAITING_APPROVAL"})
  void delete_withRunInProgress_returns409AndDeletesNothing(RunStatus status) throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    GenerationRun done = run(billing, RunStatus.SUCCESS, BASE);
    GenerationRun active = run(billing, status, BASE.plusSeconds(60));

    deleteSource(octo, billing.getId(), true)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.detail").value("the source has runs in progress"));
    assertThat(sources.findById(billing.getId())).isPresent();
    assertThat(generationRuns.findById(done.getId())).isPresent();
    assertThat(generationRuns.findById(active.getId())).isPresent();
  }

  @Test
  void list_and_create_unknownProjectOrNonMember_return404ProjectNotFound() throws Exception {
    Organization other =
        organizations.save(
            new Organization(null, null, "vcs-other", "other", "other", false, null));
    Project foreign =
        projects.save(
            new Project(
                null,
                other.getId(),
                "other/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                octo.getId()));
    String body =
        json(fields("name", "X", "slug", "x", "kind", "REPO_FILE", "specPath", REST_ROUTE));

    for (String id : List.of(foreign.getId(), "01HZZZZZZZZZZZZZZZZZZZZZZZ")) {
      mvc.perform(get(SOURCES, id).with(signedInAs(octo)))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.detail").value("project not found"));
      mvc.perform(
              post(SOURCES, id)
                  .with(csrf())
                  .with(signedInAs(octo))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.detail").value("project not found"));
    }
  }

  @Test
  void create_emptyPackageSuffixAndHeader_areTreatedAsAbsent() throws Exception {
    create(
            octo,
            fields(
                "name",
                "Billing API",
                "slug",
                "billing",
                "kind",
                "REPO_FILE",
                "specPath",
                REST_ROUTE,
                "packageSuffix",
                ""))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.packageSuffix").value(nullValue()));
    create(octo, urlSource("ext", "https://example.com/a.yaml", ""))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.urlAuthHeaderSet").value(false));
  }

  @Test
  void list_defaultFirstEvenWhenItIsNotTheOldest() throws Exception {
    sources.save(billing(project.getId()));
    jdbc.sql(
            "update spec_sources set created_at = :at where project_id = :pid and slug = 'default'")
        .param("at", java.sql.Timestamp.from(Instant.now().plusSeconds(3600)))
        .param("pid", project.getId())
        .update();

    mvc.perform(get(SOURCES, project.getId()).with(signedInAs(octo)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].slug").value("default"))
        .andExpect(jsonPath("$[1].slug").value("billing"));
  }

  @Test
  void patch_specPathOfDefaultSource_writesThroughToProject() throws Exception {
    SpecSource def = sources.findDefault(project.getId()).orElseThrow();

    patchSource(octo, def.getId(), fields("specPath", "docs/api.yaml"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.specPath").value("docs/api.yaml"));

    assertThat(sources.findById(def.getId()).orElseThrow().getSpecPath())
        .isEqualTo("docs/api.yaml");
    assertThat(projectSpecPath()).isEqualTo("docs/api.yaml");
  }

  @Test
  void patch_specPathOfNonDefaultSource_leavesProjectSpecPath() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));

    patchSource(octo, billing.getId(), fields("specPath", "docs/billing.yaml"))
        .andExpect(status().isOk());

    assertThat(projectSpecPath()).isEqualTo("openapi.yaml");
  }

  @Test
  void delete_withoutConfirm_noRunsNoVersions_returns204() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));

    deleteSource(octo, billing.getId(), false).andExpect(status().isNoContent());

    assertThat(sources.findById(billing.getId())).isEmpty();
  }

  @Test
  void delete_removesStoredArtifactsAfterCommit() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    GenerationRun first = run(billing, RunStatus.SUCCESS, BASE);
    GenerationRun second = run(billing, RunStatus.SUCCESS, BASE.plusSeconds(60));
    artifacts.save(
        new RunArtifact(null, first.getId(), "artifacts/one.zip", 10, 1, List.of(), BASE));
    artifacts.save(
        new RunArtifact(null, second.getId(), "artifacts/two.zip", 10, 1, List.of(), BASE));
    SpecSource other = sources.save(otherBilling(project.getId()));
    GenerationRun otherRun = run(other, RunStatus.SUCCESS, BASE);
    artifacts.save(
        new RunArtifact(null, otherRun.getId(), "artifacts/other.zip", 10, 1, List.of(), BASE));

    deleteSource(octo, billing.getId(), true).andExpect(status().isNoContent());

    verify(storage).delete("artifacts/one.zip");
    verify(storage).delete("artifacts/two.zip");
    verify(storage, never()).delete("artifacts/other.zip");
  }

  @Test
  void delete_storageFailureForOneKey_isBestEffort() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    GenerationRun first = run(billing, RunStatus.SUCCESS, BASE);
    GenerationRun second = run(billing, RunStatus.SUCCESS, BASE.plusSeconds(60));
    artifacts.save(
        new RunArtifact(null, first.getId(), "artifacts/one.zip", 10, 1, List.of(), BASE));
    artifacts.save(
        new RunArtifact(null, second.getId(), "artifacts/two.zip", 10, 1, List.of(), BASE));
    doThrow(new IllegalStateException("s3 down")).when(storage).delete("artifacts/one.zip");

    deleteSource(octo, billing.getId(), true).andExpect(status().isNoContent());

    assertThat(sources.findById(billing.getId())).isEmpty();
    verify(storage).delete("artifacts/one.zip");
    verify(storage).delete("artifacts/two.zip");
  }

  @Test
  void delete_rolledBack_deletesNoObjects() throws Exception {
    SpecSource billing = sources.save(billing(project.getId()));
    GenerationRun done = run(billing, RunStatus.SUCCESS, BASE);
    artifacts.save(
        new RunArtifact(null, done.getId(), "artifacts/one.zip", 10, 1, List.of(), BASE));
    run(billing, RunStatus.RUNNING, BASE.plusSeconds(60));

    deleteSource(octo, billing.getId(), true).andExpect(status().isConflict());

    verifyNoInteractions(storage);
    assertThat(rowsOf("run_artifacts", done.getId())).isEqualTo(1);
  }

  private String projectSpecPath() {
    return jdbc.sql("select spec_path from projects where id = :pid")
        .param("pid", project.getId())
        .query(String.class)
        .single();
  }

  private static SpecSource otherBilling(String projectId) {
    return new SpecSource(
        null, projectId, "Other API", "other", SpecSourceKind.REPO_FILE, REST_ROUTE, null);
  }

  private ResultActions create(User user, Map<String, String> fields) throws Exception {
    return mvc.perform(
        post(SOURCES, project.getId())
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json(fields)));
  }

  /** Like {@link #create(User, Map)}, for a URL source; a null header leaves the field out. */
  private static Map<String, String> urlSource(String slug, String url, String header) {
    Map<String, String> fields =
        new HashMap<>(Map.of("name", "External", "slug", slug, "kind", "URL", "url", url));
    if (header != null) {
      fields.put("urlAuthHeader", header);
    }
    return fields;
  }

  private static String json(Map<String, String> fields) throws JacksonException {
    return JSON.writeValueAsString(fields);
  }

  /** A body from name, value pairs. Used where the field set varies. */
  private static Map<String, String> fields(String... pairs) {
    Map<String, String> map = new HashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      map.put(pairs[i], pairs[i + 1]);
    }
    return map;
  }

  /** Bodies the service rejects with 400, one per contract rule that the other tests skip. */
  static Stream<Map<String, String>> invalidBodies() {
    String longPath = "a".repeat(256) + ".yaml";
    String longUrl = "https://example.com/" + "a".repeat(2040);
    return Stream.of(
        fields(
            "name", "Billing API", "slug", "Billing", "kind", "REPO_FILE", "specPath", REST_ROUTE),
        fields(
            "name", "Billing API", "slug", "-billing", "kind", "REPO_FILE", "specPath", REST_ROUTE),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            "specs/../billing.yaml"),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            "/specs/billing.yaml"),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            "specs//billing.yaml"),
        fields("name", "Billing API", "slug", "billing", "kind", "REPO_FILE", "specPath", longPath),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            "specs/./billing.yaml"),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            "specs/billing.txt"),
        fields("name", "Billing API", "slug", "billing", "kind", "REPO_FILE", "specPath", "specs"),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            REST_ROUTE,
            "url",
            "https://example.com/a.yaml"),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            REST_ROUTE,
            "urlAuthHeader",
            "Authorization: x"),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            REST_ROUTE,
            "packageSuffix",
            "Billing_v2"),
        fields(
            "name",
            "Billing API",
            "slug",
            "billing",
            "kind",
            "REPO_FILE",
            "specPath",
            REST_ROUTE,
            "packageSuffix",
            "a".repeat(31)),
        fields("name", "External", "slug", "ext", "kind", "URL", "url", longUrl),
        fields(
            "name",
            "External",
            "slug",
            "ext",
            "kind",
            "URL",
            "url",
            "https://example.com/a.yaml",
            "urlAuthHeader",
            "Cookie: a=b"));
  }

  private ResultActions patchSource(User user, String sid, Map<String, String> fields)
      throws Exception {
    return mvc.perform(
        patch(SOURCE, sid)
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json(fields)));
  }

  private ResultActions deleteSource(User user, String sid, boolean confirm) throws Exception {
    var request = delete(SOURCE, sid).with(csrf()).with(signedInAs(user));
    return mvc.perform(confirm ? request.param("confirm", "true") : request);
  }

  private ResultActions usage(User user, String sid) throws Exception {
    return mvc.perform(get(SOURCE + "/usage", sid).with(signedInAs(user)));
  }

  /** A URL source whose header, when given, is stored encrypted under the source's own id. */
  private SpecSource storedUrlSource(String slug, String header) {
    SpecSource source =
        new SpecSource(
            null,
            project.getId(),
            "External",
            slug,
            SpecSourceKind.URL,
            null,
            "https://example.com/a.yaml");
    if (header != null) {
      source.setUrlAuthHeaderEnc(cipher.encrypt(header, headerContext(source.getId())));
    }
    return sources.save(source);
  }

  /** A PATCH that leaves the stored header as it was: the bytes do not change. */
  private void assertHeaderKeptBy(Map<String, String> body) throws Exception {
    SpecSource ext = storedUrlSource("ext", "Authorization: t0k");
    String before = sources.findById(ext.getId()).orElseThrow().getUrlAuthHeaderEnc();

    patchSource(octo, ext.getId(), body)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.urlAuthHeaderSet").value(true));
    assertThat(sources.findById(ext.getId()).orElseThrow().getUrlAuthHeaderEnc()).isEqualTo(before);
  }

  private static SecretContext headerContext(String sourceId) {
    return new SecretContext("spec_sources", "url_auth_header_enc", sourceId);
  }

  private void release(SpecSource source, GenerationRun run, String version) {
    SdkVersion released =
        new SdkVersion(
            null, project.getId(), version, run.getId(), ChangeType.MINOR, "changelog", BASE);
    released.setSpecSourceId(source.getId());
    sdkVersions.save(released);
  }

  private SpecSnapshot snapshotOf(SpecSource source, String contentHash) {
    SpecSnapshot snapshot =
        new SpecSnapshot(null, project.getId(), contentHash, "openapi: 3.1.0", "{}", "1.0.0");
    snapshot.setSpecSourceId(source.getId());
    return snapshots.save(snapshot);
  }

  /** The rows of a run-child table that belong to one run. The table name is a constant. */
  private long rowsOf(String table, String runId) {
    return jdbc.sql("select count(*) from " + table + " where run_id = :run")
        .param("run", runId)
        .query(Long.class)
        .single();
  }

  /** PATCH bodies a REPO_FILE source rejects with 400. */
  static Stream<Map<String, String>> invalidRepoFilePatches() {
    return Stream.of(
        fields("name", "   "),
        fields("packageSuffix", "Billing_v2"),
        fields("specPath", "specs/../billing.yaml"),
        fields("specPath", "  "),
        fields("specPath", "specs/./billing.yaml"),
        fields("specPath", "specs/billing.txt"),
        fields("url", "https://example.com/a.yaml"),
        fields("urlAuthHeader", "Authorization: x"));
  }

  private static SpecSource billing(String projectId) {
    return new SpecSource(
        null, projectId, "Billing API", "billing", SpecSourceKind.REPO_FILE, REST_ROUTE, null);
  }

  private GenerationRun run(SpecSource source, RunStatus status, Instant createdAt) {
    GenerationRun run =
        new GenerationRun(
            null, project.getId(), config.getId(), RunTrigger.MANUAL, false, createdAt);
    run.setSpecSourceId(source.getId());
    run.setStatus(status);
    return generationRuns.save(run);
  }

  /** The default source comes from the trigger that inserts the project row. */
  private Project newProject(String repo) {
    return projects.save(
        new Project(
            null, acme.getId(), repo, "openapi.yaml", "main", OutputMode.APPEND, octo.getId()));
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
