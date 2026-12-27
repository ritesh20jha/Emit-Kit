package dev.emitkit.api.webhooks;

import static dev.emitkit.common.flags.FeatureFlag.PR_PREVIEWS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * PRV-01 (task 1): the {@code pr_previews} project setting, read with the project and changed with
 * {@code PATCH /api/v1/projects/{id}/settings} behind the {@code PR_PREVIEWS} flag. Runs against
 * Postgres, Redis and RabbitMQ.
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
  private static final String ON = "{\"prPreviews\":\"ON\"}";
  private static final String MISTYPED = "{\"prPreviews\":\"MAYBE\"}";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;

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
