package dev.emitkit.api.audit;

import static dev.emitkit.domain.Role.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.projects.SaveSpecRequest;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.vcs.GitBlob;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AUD-02 task 1: the project, config and spec actions write one audit row each, in the same
 * transaction as the change they describe. Audit rows cannot be deleted, so every test works on a
 * fresh organization or project and selects rows by its ids, never by a count of the table.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})
class AUD02V1ActionsIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PROJECTS = "/api/v1/orgs/{orgId}/projects";
  private static final String PROJECT = "/api/v1/projects/{id}";
  private static final String CONFIG = "/api/v1/projects/{id}/config";
  private static final String SPEC = "/api/v1/projects/{id}/spec";
  private static final String REPO = "acme/api";
  private static final String SPEC_PATH = "openapi.yaml";
  private static final String SPEC_V1 =
      """
      openapi: 3.1.0
      info:
        title: Pets
        version: 1.2.3
      paths: {}
      """;
  private static final String SPEC_V2 =
      """
      openapi: 3.1.0
      info:
        title: Pets
        version: 1.3.0
      paths: {}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;

  @MockitoBean private VcsProvider vcsProvider;
  @MockitoSpyBean private AuditRecorder recorder;
  @MockitoSpyBean private ProjectConfigRepository configSpy;
  @Autowired private PlatformTransactionManager transactions;

  private InMemoryVcsClient vcs;

  /** A fresh VCS fake per test, holding the repo {@link #REPO} with its spec on main. */
  private void newVcs() {
    vcs = new InMemoryVcsClient();
    when(vcsProvider.forProject(anyString())).thenReturn(vcs);
    vcs.createRepo("acme", "api", false);
    vcs.putFile(REPO, SPEC_PATH, SPEC_V1, null, "add spec", "main");
  }

  // ---- project.create ----------------------------------------------------------------------

  @Test
  void projectCreate_recordsActorTargetOrg() throws Exception {
    newVcs();
    Fixture f = newOrg();

    createProject(f, "EXISTING", REPO).andExpect(status().isCreated());

    String projectId = onlyProject(f).getId();
    assertThat(onlyRow(projectId))
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "project.create")
        .containsEntry("target_type", "project")
        .containsEntry("target_id", projectId);
    assertThat(metadata(onlyRow(projectId))).isEqualTo(JSON.readTree("{}"));
  }

  @Test
  void projectCreate_createNewRepo_alsoOneRow() throws Exception {
    newVcs();
    Fixture f = newOrg();
    String repo = "acme/new-" + lower(Ids.newUlid());

    createProject(f, "NEW", repo).andExpect(status().isCreated());

    String projectId = onlyProject(f).getId();
    assertThat(onlyRow(projectId))
        .containsEntry("action", "project.create")
        .containsEntry("org_id", f.org().getId());
  }

  @Test
  void projectCreate_webhookFailure_writesNothing() throws Exception {
    newVcs();
    Fixture f = newOrg();
    vcs.failNext("registerWebhook", new VcsAuthException("no hook scope"));

    createProject(f, "EXISTING", REPO).andExpect(status().isUnauthorized());

    assertThat(rowsWhere("org_id", f.org().getId())).isEmpty();
  }

  @Test
  void projectCreate_auditWriteFails_projectAndWebhookRemoved() throws Exception {
    newVcs();
    Fixture f = newOrg();
    failAudit(f.org().getId(), "project.create");

    createProject(f, "EXISTING", REPO).andExpect(status().is5xxServerError());

    assertThat(projects.findByOrgId(f.org().getId())).isEmpty();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from project_configs pc join projects p on p.id = pc.project_id"
                    + " where p.org_id = ?",
                Integer.class,
                f.org().getId()))
        .isZero();
    assertThat(vcs.calls("deleteWebhook")).hasSize(1);
    assertThat(vcs.webhooks(REPO)).isEmpty();
    assertThat(rowsWhere("org_id", f.org().getId())).isEmpty();
  }

  // ---- project.delete ----------------------------------------------------------------------

  @Test
  void projectDelete_recordsProjectTarget() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);

    mvc.perform(delete(PROJECT, project.getId()).with(csrf()).with(signedInAs(f.admin())))
        .andExpect(status().isNoContent());

    assertThat(onlyRow(project.getId()))
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "project.delete")
        .containsEntry("target_type", "project")
        .containsEntry("target_id", project.getId());
    assertThat(metadata(onlyRow(project.getId()))).isEqualTo(JSON.readTree("{}"));
  }

  @Test
  void projectDelete_calledTwice_secondWritesNothing() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);

    mvc.perform(delete(PROJECT, project.getId()).with(csrf()).with(signedInAs(f.admin())))
        .andExpect(status().isNoContent());
    mvc.perform(delete(PROJECT, project.getId()).with(csrf()).with(signedInAs(f.admin())))
        .andExpect(status().isNotFound());

    assertThat(rowsFor(project.getId(), "project.delete")).hasSize(1);
  }

  // ---- config.update -----------------------------------------------------------------------

  @Test
  void configUpdate_recordsChangedFieldNamesOnly() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);
    putConfig(f.admin(), project, changes()).andExpect(status().isOk());

    putConfig(f.admin(), project, changes("sdkLanguages", List.of("typescript", "java")))
        .andExpect(status().isOk());

    assertThat(configUpdateRows(project.getId())).hasSize(2);
    Map<String, Object> row = configUpdateRows(project.getId()).getLast();
    assertThat(row)
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("target_type", "project")
        .containsEntry("target_id", project.getId());
    assertThat(metadata(row)).isEqualTo(JSON.readTree("{\"changedFields\":[\"sdkLanguages\"]}"));
  }

  @Test
  void configUpdate_keyKept_aiApiKeyNotListed() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);
    putConfig(f.admin(), project, changes("aiApiKey", "sk-old")).andExpect(status().isOk());
    String storedBefore = configs.findLatest(project.getId()).orElseThrow().getAiApiKeyEnc();

    // The key is omitted, so the stored key is kept, re-encrypted for the new row.
    putConfig(f.admin(), project, changes()).andExpect(status().isOk());

    assertThat(configs.findLatest(project.getId()).orElseThrow().getAiApiKeyEnc())
        .isNotEqualTo(storedBefore);
    Map<String, Object> row = configUpdateRows(project.getId()).getLast();
    assertThat(changedFields(row)).doesNotContain("aiApiKey").isEmpty();
  }

  @Test
  void configUpdate_keyReplaced_listsFieldNameNeverValue() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);
    putConfig(f.admin(), project, changes()).andExpect(status().isOk());

    putConfig(f.admin(), project, changes("aiApiKey", "sk-new-secret")).andExpect(status().isOk());

    Map<String, Object> row = configUpdateRows(project.getId()).getLast();
    assertThat(changedFields(row)).containsExactly("aiApiKey");
    assertThat((String) row.get("metadata")).doesNotContain("sk-new-secret");
  }

  @Test
  void configUpdate_validationError_writesNothing() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);
    putConfig(f.admin(), project, changes()).andExpect(status().isOk());
    int before = configUpdateRows(project.getId()).size();

    putConfig(f.admin(), project, changes("outputs", List.of())).andExpect(status().isBadRequest());

    assertThat(configUpdateRows(project.getId())).hasSize(before);
  }

  @Test
  void configUpdate_versionClash_writesNothing() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);
    putConfig(f.admin(), project, changes()).andExpect(status().isOk());
    int before = configUpdateRows(project.getId()).size();
    // The save reads the latest version as absent, so it asks for version 1 again and the unique
    // (project, version) key refuses it.
    doReturn(Optional.empty()).when(configSpy).findLatest(project.getId());

    putConfig(f.admin(), project, changes("outputDir", "generated/"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"));

    assertThat(configUpdateRows(project.getId())).hasSize(before);
  }

  // ---- spec.update -------------------------------------------------------------------------

  @Test
  void specUpdate_recordsOneRowPerCommit() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);

    String body =
        saveSpec(f.admin(), project, SPEC_V2, GitBlob.sha(SPEC_V1))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String returned = JsonPath.read(body, "$.commitSha");

    assertThat(rowsFor(project.getId(), "spec.update")).hasSize(1);
    Map<String, Object> row = rowsFor(project.getId(), "spec.update").getFirst();
    assertThat(row)
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("target_type", "project")
        .containsEntry("target_id", project.getId());
    assertThat(metadata(row)).isEqualTo(JSON.readTree("{\"commitSha\":\"" + returned + "\"}"));
  }

  @Test
  void specUpdate_conflict_writesNothing() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);

    saveSpec(f.admin(), project, SPEC_V2, "0".repeat(40))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SPEC_CONFLICT"));

    assertThat(rowsWhere("target_id", project.getId())).isEmpty();
  }

  @Test
  void specUpdate_auditWriteFails_saveStillSucceeds() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = project(f);
    failAudit(f.org().getId(), "spec.update");

    saveSpec(f.admin(), project, SPEC_V2, GitBlob.sha(SPEC_V1))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.commitSha").isString());

    assertThat(vcs.file(REPO, SPEC_PATH).content()).isEqualTo(SPEC_V2);
    assertAuditAttempted(f.org().getId(), "spec.update");
    assertThat(rowsWhere("target_id", project.getId())).isEmpty();
  }

  // ---- helpers -----------------------------------------------------------------------------

  /** Checks that the recorder was asked to write {@code action} in {@code orgId}. */
  private void assertAuditAttempted(String orgId, String action) {
    new TransactionTemplate(transactions)
        .executeWithoutResult(
            status -> verify(recorder).record(eq(orgId), eq(action), any(), any(), any()));
  }

  /**
   * Makes the audit write of {@code action} in {@code orgId} fail. The stub is set inside a
   * transaction because the recorder's proxy requires one even for the stubbing call.
   */
  private void failAudit(String orgId, String action) {
    new TransactionTemplate(transactions)
        .executeWithoutResult(status ->
            doThrow(new IllegalStateException("audit store unavailable"))
                .when(recorder)
                .record(eq(orgId), eq(action), any(), any(), any()));
  }

  /** A fresh organization with one admin member, so no other test shares its ids. */
  private record Fixture(Organization org, User admin) {}

  private Fixture newOrg() {
    String slug = "aud02" + lower(Ids.newUlid());
    Organization org =
        organizations.save(new Organization(null, null, slug, slug, slug, false, null));
    User admin = user();
    orgMembers.save(new OrgMember(org.getId(), admin.getId(), ADMIN, RoleSource.SYNC));
    return new Fixture(org, admin);
  }

  private User user() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    String login = "u" + lower(Ids.newUlid());
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/u/" + githubId));
  }

  /** A project of the fixture's org, with no webhook and no config. */
  private Project project(Fixture f) {
    return projects.save(
        new Project(
            null, f.org().getId(), REPO, SPEC_PATH, "main", OutputMode.APPEND, f.admin().getId()));
  }

  private ResultActions createProject(Fixture f, String mode, String repo) throws Exception {
    String body =
        """
        {"mode":"%s","repo":"%s","specPath":"%s","defaultBranch":"main",\
        "outputMode":"APPEND","outputRepo":null}\
        """
            .formatted(mode, repo, SPEC_PATH);
    return mvc.perform(
        post(PROJECTS, f.org().getId())
            .with(csrf())
            .with(signedInAs(f.admin()))
            .contentType("application/json")
            .content(body));
  }

  private ResultActions putConfig(User user, Project project, Map<String, Object> changes)
      throws Exception {
    return mvc.perform(
        put(CONFIG, project.getId())
            .with(csrf())
            .with(signedInAs(user))
            .contentType("application/json")
            .content(configBody(changes)));
  }

  /** The valid config body with {@code changes} applied. A null value is sent as JSON null. */
  private static String configBody(Map<String, Object> changes) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("outputs", List.of("SDK"));
    body.put("sdkLanguages", List.of("typescript"));
    body.put("outputDir", ".emitkit/");
    body.put("versionStrategy", "EMITKIT_MANAGED");
    body.put("breakingGate", "ALLOW");
    body.put("lintFailOn", "NEVER");
    body.put("mavenGroupId", "dev.emitkit");
    body.put("mavenArtifactId", "api");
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

  private ResultActions saveSpec(User user, Project project, String content, String sha)
      throws Exception {
    String body = JSON.writeValueAsString(new SaveSpecRequest(content, sha, null, false));
    return mvc.perform(
        put(SPEC, project.getId())
            .with(csrf())
            .with(signedInAs(user))
            .contentType("application/json")
            .content(body));
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }

  private Project onlyProject(Fixture f) {
    List<Project> found = projects.findByOrgId(f.org().getId());
    assertThat(found).hasSize(1);
    return found.getFirst();
  }

  /** The one row whose target is {@code targetId}; fails when there is not exactly one. */
  private Map<String, Object> onlyRow(String targetId) {
    List<Map<String, Object>> rows = rowsWhere("target_id", targetId);
    assertThat(rows).hasSize(1);
    return rows.getFirst();
  }

  private List<Map<String, Object>> rowsFor(String targetId, String action) {
    return rowsWhere("target_id", targetId).stream()
        .filter(row -> action.equals(row.get("action")))
        .toList();
  }

  /** The config.update rows of a project, in the order they were written. */
  private List<Map<String, Object>> configUpdateRows(String projectId) {
    return rowsFor(projectId, "config.update");
  }

  /**
   * The rows whose {@code column} is {@code value}; {@code column} is a fixed name in this class.
   */
  private List<Map<String, Object>> rowsWhere(String column, String value) {
    return jdbc.queryForList(
        "select org_id, actor_type, actor_id, action, target_type, target_id,"
            + " metadata::text as metadata from audit_events where "
            + column
            + " = ? order by created_at",
        value);
  }

  private static JsonNode metadata(Map<String, Object> row) {
    return JSON.readTree((String) row.get("metadata"));
  }

  private static List<String> changedFields(Map<String, Object> row) {
    List<String> names = new ArrayList<>();
    metadata(row).get("changedFields").forEach(name -> names.add(name.asText()));
    return names;
  }

  private static String lower(String ulid) {
    return ulid.toLowerCase(Locale.ROOT);
  }
}
