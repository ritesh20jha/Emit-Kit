package dev.emitkit.api.projects;

import static dev.emitkit.common.flags.FeatureFlag.SDK_GO;
import static dev.emitkit.domain.Role.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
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
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * CFG-01: the v2 config fields (Go module path, NuGet id, Kotlin coordinates, docs base path and
 * the generate-tests switch) are saved, returned, and named in the config.update audit row. Runs
 * against Postgres and Redis like PRJ-04. Flags are switched through {@link FlagSwitch}.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class CFG01ConfigV2IT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String CONFIG = "/api/v1/projects/{id}/config";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private MockMvc mvc;
  @Autowired private FlagSwitch flags;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private OAuthAccountRepository oauth;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;

  private Organization acme;
  private User octo;
  private Project project;

  @BeforeEach
  void resetData() {
    flags.resetAll();
    configs.deleteAll();
    projects.deleteAll();
    orgMembers.deleteAll();
    organizations.deleteAll();
    oauth.deleteAll();
    users.deleteAll();
    acme =
        organizations.save(new Organization(null, null, "vcs-acme", "acme", "acme", false, null));
    octo = users.save(new User(null, 1L, "octo", null, null, "https://avatars.example.com/u/1"));
    orgMembers.save(new OrgMember(acme.getId(), octo.getId(), ADMIN, RoleSource.SYNC));
    project =
        projects.save(
            new Project(
                null,
                acme.getId(),
                "acme/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                octo.getId()));
    configs.save(DefaultConfig.version1(project.getId(), octo.getId()));
  }

  @Test
  void saveGoWithFlagOff_returns400WithSdkLanguagesError() throws Exception {
    MvcErrors errors =
        errorsOf(
            putConfig(
                octo,
                changes(
                    "sdkLanguages",
                    List.of("typescript", "go"),
                    "goModulePath",
                    "github.com/acme/pets-sdk")));

    assertThat(errors.fields()).containsExactly("sdkLanguages");
    assertThat(versions()).hasSize(1);
  }

  @Test
  void saveGoWithFlagOn_persistsModulePath() throws Exception {
    flags.allowOrgs(SDK_GO, acme.getId());

    putConfig(
            octo,
            changes(
                "sdkLanguages",
                List.of("typescript", "go"),
                "goModulePath",
                "github.com/acme/pets-sdk"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.goModulePath").value("github.com/acme/pets-sdk"));
  }

  @Test
  void generateTestsNull_storesTrue() throws Exception {
    // Store false first, so a null that wrongly kept the old value would show as false.
    putConfig(octo, changes("generateTests", false))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.generateTests").value(false));

    putConfig(octo, changes("generateTests", null))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.generateTests").value(true));
  }

  @Test
  void generateTestsFalse_storedAsSent() throws Exception {
    putConfig(octo, changes("generateTests", false))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.generateTests").value(false));
  }

  @Test
  void packageFields_storedBlankAsNull_returnedInResponse() throws Exception {
    putConfig(
            octo,
            changes(
                "nugetPackageId", "Acme.Pets",
                "kotlinGroupId", "dev.acme",
                "kotlinArtifactId", "pets-sdk",
                "docsSiteBasePath", "/docs",
                "goModulePath", "  "))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.nugetPackageId").value("Acme.Pets"))
        .andExpect(jsonPath("$.kotlinGroupId").value("dev.acme"))
        .andExpect(jsonPath("$.kotlinArtifactId").value("pets-sdk"))
        .andExpect(jsonPath("$.docsSiteBasePath").value("/docs"))
        .andExpect(jsonPath("$.goModulePath").value((Object) null));
  }

  @Test
  void changedGoModulePath_auditRowNamesFieldNeverValue() throws Exception {
    flags.allowOrgs(SDK_GO, acme.getId());
    putConfig(
            octo,
            changes(
                "sdkLanguages",
                List.of("typescript", "go"),
                "goModulePath",
                "github.com/acme/pets-sdk"))
        .andExpect(status().isOk());

    putConfig(
            octo,
            changes(
                "sdkLanguages",
                List.of("typescript", "go"),
                "goModulePath",
                "github.com/acme/pets-sdk-v2"))
        .andExpect(status().isOk());

    List<Map<String, Object>> rows = configUpdateRows();
    assertThat(rows).hasSize(2);
    Map<String, Object> last = rows.getLast();
    assertThat(changedFields(last)).containsExactly("goModulePath");
    assertThat((String) last.get("metadata")).doesNotContain("pets-sdk");
  }

  @Test
  void flippedGenerateTests_auditRowNamesField() throws Exception {
    // The project starts with generateTests true, so sending false is a flip.
    putConfig(octo, changes("generateTests", false)).andExpect(status().isOk());

    List<Map<String, Object>> rows = configUpdateRows();
    assertThat(changedFields(rows.getLast())).containsExactly("generateTests");
  }

  /** The config.update rows of the project, in the order they were written. */
  private List<Map<String, Object>> configUpdateRows() {
    return jdbc.queryForList(
        "select metadata::text as metadata from audit_events"
            + " where target_id = ? and action = 'config.update' order by created_at, id",
        project.getId());
  }

  private static List<String> changedFields(Map<String, Object> row) {
    JsonNode metadata = JSON.readTree((String) row.get("metadata"));
    List<String> names = new ArrayList<>();
    metadata.get("changedFields").forEach(name -> names.add(name.asText()));
    return names;
  }

  /** The field names of a validation response's errors. */
  private record MvcErrors(List<String> fields) {}

  private MvcErrors errorsOf(ResultActions result) throws Exception {
    String body =
        result
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    List<String> fields = JsonPath.read(body, "$.errors[*].field");
    return new MvcErrors(fields);
  }

  private ResultActions putConfig(User user, Map<String, Object> changes) throws Exception {
    return mvc.perform(
        put(CONFIG, project.getId())
            .with(csrf())
            .with(signedInAs(user))
            .contentType("application/json")
            .content(body(changes)));
  }

  /** The valid config body with {@code changes} applied. A null value is sent as JSON null. */
  private static String body(Map<String, Object> changes) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("outputs", List.of("SDK"));
    body.put("sdkLanguages", List.of("typescript"));
    body.put("outputDir", ".emitkit/");
    body.put("versionStrategy", "EMITKIT_MANAGED");
    body.put("breakingGate", "ALLOW");
    body.put("lintFailOn", "NEVER");
    body.putAll(changes);
    return JSON.writeValueAsString(body);
  }

  /** Pairs of field name and value, in order; the values may be null. */
  private static Map<String, Object> changes(Object... fieldsAndValues) {
    Map<String, Object> changes = new LinkedHashMap<>();
    for (int i = 0; i < fieldsAndValues.length; i += 2) {
      changes.put((String) fieldsAndValues[i], fieldsAndValues[i + 1]);
    }
    return changes;
  }

  private List<ProjectConfig> versions() {
    return configs.findAll().stream()
        .filter(c -> c.getProjectId().equals(project.getId()))
        .toList();
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
