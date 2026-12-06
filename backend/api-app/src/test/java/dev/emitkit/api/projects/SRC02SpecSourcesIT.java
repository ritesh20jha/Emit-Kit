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
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunLogRepository;
import dev.emitkit.domain.GenerationRunRepository;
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
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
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
  @Autowired private GenerationRunRepository generationRuns;
  @Autowired private GenerationRunLogRepository logs;
  @Autowired private LintResultRepository lintResults;
  @Autowired private SdkVersionRepository sdkVersions;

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
  void multiSpecFlagOff_writesReturn404() throws Exception {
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
    assertThat(sources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId())).hasSize(1);
  }

  @Test
  void create_urlKindWithSpecUrlFlagOff_returns404() throws Exception {
    flags.set(SPEC_URL, false);

    create(octo, urlSource("ext", "https://example.com/a.yaml", null))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("project not found"));
    assertThat(sources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId())).hasSize(1);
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
