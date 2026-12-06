package dev.emitkit.api.projects;

import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.domain.OAuthAccountRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.vcs.GitBlob;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
@Import({RedisTestConfig.class, PostgresTestConfig.class})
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
  private static final String URL_SPEC = "{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"Feed\"}}";
  private static final String UNKNOWN_SOURCE_ID = "01ZZZZZZZZZZZZZZZZZZZZZZZZ";

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private OAuthAccountRepository oauth;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private SpecSourceRepository sources;
  @Autowired private SpecSnapshotRepository snapshots;

  @MockitoBean private VcsProvider vcsProvider;

  private InMemoryVcsClient vcs;

  @BeforeEach
  void resetData() {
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
    snapshot(project, feed, "{\"info\":{\"title\":\"Old\"}}");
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

  /** Only the fixture writes from {@link #resetData()} have reached the VCS, so no save did. */
  private void assertNoSaveReachedVcs() {
    assertThat(vcs.calls("putFile")).hasSize(2);
  }

  private SpecSource repoSource(Project project, String slug, String specPath) {
    return sources.save(
        new SpecSource(
            null, project.getId(), slug, slug, SpecSourceKind.REPO_FILE, specPath, null));
  }

  private SpecSource urlSource(Project project, String slug, String url) {
    return sources.save(
        new SpecSource(null, project.getId(), slug, slug, SpecSourceKind.URL, null, url));
  }

  private void snapshot(Project project, SpecSource source, String content) {
    SpecSnapshot snapshot =
        new SpecSnapshot(null, project.getId(), GitBlob.sha(content), content, "{}", "1.0.0");
    snapshot.setSpecSourceId(source.getId());
    snapshots.save(snapshot);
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
