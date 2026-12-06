package dev.emitkit.api.audit;

import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.RunStatus.AWAITING_APPROVAL;
import static dev.emitkit.domain.RunStatus.RUNNING;
import static dev.emitkit.domain.RunStatus.SUCCESS;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberId;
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
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.vcs.GitBlob;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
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
 * AUD-02 tasks 1-3: the project, config, spec, run and member actions write one audit row each, in
 * the same transaction as the change they describe. Audit rows cannot be deleted, so every test
 * works on a fresh organization or project and selects rows by its ids, never by a count of the
 * table.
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
  private static final String RUNS = "/api/v1/projects/{id}/runs";
  private static final String CANCEL = "/api/v1/runs/{runId}/cancel";
  private static final String RERUN = "/api/v1/runs/{runId}/rerun";
  private static final String APPROVAL = "/api/v1/runs/{runId}/approval";
  private static final String MEMBER = "/api/v1/orgs/{orgId}/members/{userId}";
  private static final String WEBHOOK = "/webhooks/github";
  private static final String WEBHOOK_SECRET = "aud02-webhook-secret";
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
  @Autowired private GenerationRunRepository generationRuns;
  @Autowired private RunApprovalRepository approvals;
  @Autowired private SecretCipher cipher;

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

  // ---- run.trigger -------------------------------------------------------------------------

  @Test
  void runTrigger_fromUser_actorUser() throws Exception {
    Fixture f = newOrg();
    Project project = projectWithConfig(f);

    String body =
        startRun(f.admin(), project.getId(), "{\"dryRun\":false}")
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();

    String runId = JsonPath.read(body, "$.id");
    Map<String, Object> row = onlyRow(runId);
    assertThat(row)
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "run.trigger")
        .containsEntry("target_type", "run")
        .containsEntry("target_id", runId);
    assertThat(metadata(row)).isEqualTo(JSON.readTree("{\"trigger\":\"MANUAL\",\"dryRun\":false}"));
  }

  @Test
  void runTrigger_fromWebhook_actorWebhook() throws Exception {
    Fixture f = newOrg();
    Project project = webhookProject(f);

    String body =
        deliverPush(project)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    String runId = JsonPath.read(body, "$.runId");
    Map<String, Object> row = onlyRow(runId);
    assertThat(row)
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "WEBHOOK")
        .containsEntry("action", "run.trigger")
        .containsEntry("target_type", "run")
        .containsEntry("target_id", runId);
    assertThat(row.get("actor_id")).isNull();
    assertThat(metadata(row))
        .isEqualTo(JSON.readTree("{\"trigger\":\"WEBHOOK\",\"dryRun\":false}"));
  }

  @Test
  void runTrigger_unknownProject_writesNothing() throws Exception {
    Fixture f = newOrg();

    startRun(f.admin(), Ids.newUlid(), "{\"dryRun\":false}").andExpect(status().isNotFound());

    assertThat(rowsWhere("actor_id", f.admin().getId())).isEmpty();
  }

  // ---- run.cancel --------------------------------------------------------------------------

  @Test
  void runCancel_recordsRunTarget() throws Exception {
    Fixture f = newOrg();
    GenerationRun run = run(projectWithConfig(f), RUNNING);

    mvc.perform(post(CANCEL, run.getId()).with(csrf()).with(signedInAs(f.admin())))
        .andExpect(status().isOk());

    Map<String, Object> row = onlyRow(run.getId());
    assertThat(row)
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "run.cancel")
        .containsEntry("target_type", "run")
        .containsEntry("target_id", run.getId());
    assertThat(metadata(row)).isEqualTo(JSON.readTree("{}"));
  }

  @Test
  void runCancel_whenNotCancellable_writesNothing() throws Exception {
    Fixture f = newOrg();
    GenerationRun run = run(projectWithConfig(f), SUCCESS);

    mvc.perform(post(CANCEL, run.getId()).with(csrf()).with(signedInAs(f.admin())))
        .andExpect(status().isConflict());

    assertThat(rowsWhere("target_id", run.getId())).isEmpty();
  }

  // ---- run.rerun ---------------------------------------------------------------------------

  @Test
  void rerun_recordsSourceRunMetadata() throws Exception {
    Fixture f = newOrg();
    GenerationRun parent = run(projectWithConfig(f), SUCCESS);

    String body =
        mvc.perform(post(RERUN, parent.getId()).with(csrf()).with(signedInAs(f.admin())))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();

    String rerunId = JsonPath.read(body, "$.id");
    // Only run.rerun: the rerun does not go through the audited create, so no run.trigger row.
    List<Map<String, Object>> rows = rowsWhere("target_id", rerunId);
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst())
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "run.rerun")
        .containsEntry("target_type", "run");
    assertThat(metadata(rows.getFirst()))
        .isEqualTo(JSON.readTree("{\"sourceRunId\":\"" + parent.getId() + "\"}"));
  }

  // ---- run.approve and run.reject ----------------------------------------------------------

  @Test
  void approve_recordsRunApprove() throws Exception {
    Fixture f = newOrg();
    GenerationRun run = awaiting(projectWithConfig(f));

    decide(f.admin(), run, "{\"decision\":\"APPROVED\",\"comment\":\"ship it\"}")
        .andExpect(status().isOk());

    Map<String, Object> row = onlyRow(run.getId());
    assertThat(row)
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "run.approve")
        .containsEntry("target_type", "run")
        .containsEntry("target_id", run.getId());
    assertThat(metadata(row)).isEqualTo(JSON.readTree("{}"));
  }

  @Test
  void reject_recordsRunRejectNotApprove() throws Exception {
    Fixture f = newOrg();
    GenerationRun run = awaiting(projectWithConfig(f));

    decide(f.admin(), run, "{\"decision\":\"REJECTED\",\"comment\":\"secret-comment\"}")
        .andExpect(status().isOk());

    Map<String, Object> row = onlyRow(run.getId());
    assertThat(row)
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "run.reject")
        .containsEntry("target_type", "run");
    assertThat(metadata(row)).isEqualTo(JSON.readTree("{}"));
    assertThat((String) row.get("metadata")).doesNotContain("secret-comment");
    assertThat(rowsFor(run.getId(), "run.approve")).isEmpty();
  }

  @Test
  void approvalNotAwaiting_writesNothing() throws Exception {
    Fixture f = newOrg();
    GenerationRun run = run(projectWithConfig(f), SUCCESS);

    decide(f.admin(), run, "{\"decision\":\"APPROVED\"}").andExpect(status().isConflict());

    assertThat(rowsWhere("target_id", run.getId())).isEmpty();
  }

  // ---- spec.update with generate ------------------------------------------------------------

  @Test
  void specUpdateWithGenerate_writesSpecUpdateAndRunTrigger() throws Exception {
    newVcs();
    Fixture f = newOrg();
    Project project = projectWithConfig(f);

    String body =
        saveSpec(f.admin(), project, SPEC_V2, GitBlob.sha(SPEC_V1), true)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.runId").isString())
            .andReturn()
            .getResponse()
            .getContentAsString();

    String runId = JsonPath.read(body, "$.runId");
    assertThat(rowsFor(project.getId(), "spec.update")).hasSize(1);
    assertThat(onlyRow(runId))
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "run.trigger")
        .containsEntry("target_type", "run");
    // Both rows target one of the two ids, so the order by created_at, then id, is the write order.
    assertThat(
            jdbc.queryForList(
                "select action from audit_events where target_id in (?, ?)"
                    + " order by created_at, id",
                String.class,
                project.getId(),
                runId))
        .containsExactly("spec.update", "run.trigger");
  }

  // ---- member.role_change ------------------------------------------------------------------

  @Test
  void roleChange_recordsNewRoleInMetadata() throws Exception {
    Fixture f = newOrg();
    User target = user();
    orgMembers.save(new OrgMember(f.org().getId(), target.getId(), Role.VIEWER, RoleSource.SYNC));

    changeRole(f.admin(), f.org(), target, "EDITOR").andExpect(status().isOk());

    Map<String, Object> row = onlyRow(target.getId());
    assertThat(row)
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "member.role_change")
        .containsEntry("target_type", "member")
        .containsEntry("target_id", target.getId());
    assertThat(metadata(row)).isEqualTo(JSON.readTree("{\"role\":\"EDITOR\"}"));
  }

  @Test
  void roleChange_asEditor_forbiddenAndWritesNothing() throws Exception {
    Fixture f = newOrg();
    User editor = user();
    orgMembers.save(new OrgMember(f.org().getId(), editor.getId(), Role.EDITOR, RoleSource.SYNC));
    User target = user();
    orgMembers.save(new OrgMember(f.org().getId(), target.getId(), Role.VIEWER, RoleSource.SYNC));

    changeRole(editor, f.org(), target, "ADMIN").andExpect(status().isForbidden());

    assertThat(rowsWhere("target_id", target.getId())).isEmpty();
    assertThat(orgMembers.findById(new OrgMemberId(f.org().getId(), target.getId())))
        .hasValueSatisfying(member -> assertThat(member.getRole()).isEqualTo(Role.VIEWER));
  }

  @Test
  void demoteLastAdmin_rejectedAndWritesNothing() throws Exception {
    Fixture f = newOrg();

    changeRole(f.admin(), f.org(), f.admin(), "VIEWER")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(rowsWhere("target_id", f.admin().getId())).isEmpty();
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
    return saveSpec(user, project, content, sha, false);
  }

  private ResultActions saveSpec(
      User user, Project project, String content, String sha, boolean generate) throws Exception {
    String body = JSON.writeValueAsString(new SaveSpecRequest(content, sha, null, generate));
    return mvc.perform(
        put(SPEC, project.getId())
            .with(csrf())
            .with(signedInAs(user))
            .contentType("application/json")
            .content(body));
  }

  /** A project of the fixture's org with a config at version 1, so runs can be created on it. */
  private Project projectWithConfig(Fixture f) {
    Project project = project(f);
    config(project, f.admin());
    return project;
  }

  /** A project with a webhook secret and a config. Its repository is unique to the test. */
  private Project webhookProject(Fixture f) {
    String repo = "acme/hook-" + lower(Ids.newUlid());
    Project project =
        projects.save(
            new Project(
                null,
                f.org().getId(),
                repo,
                SPEC_PATH,
                "main",
                OutputMode.APPEND,
                f.admin().getId()));
    project.setWebhookSecretEnc(
        cipher.encrypt(
            WEBHOOK_SECRET, new SecretContext("projects", "webhook_secret_enc", project.getId())));
    projects.save(project);
    config(project, f.admin());
    return project;
  }

  private ProjectConfig config(Project project, User creator) {
    return configs.save(
        new ProjectConfig(
            null, project.getId(), 1, VersionStrategy.EMITKIT_MANAGED, creator.getId()));
  }

  /** A run of the project in {@code status}, saved directly as test data. */
  private GenerationRun run(Project project, RunStatus status) {
    ProjectConfig config = configs.findLatest(project.getId()).orElseThrow();
    GenerationRun run =
        new GenerationRun(null, project.getId(), config.getId(), RunTrigger.MANUAL, false, null);
    run.setStatus(status);
    return generationRuns.saveAndFlush(run);
  }

  /** A run waiting at the breaking-change gate, with its approval row still undecided. */
  private GenerationRun awaiting(Project project) {
    GenerationRun run = run(project, AWAITING_APPROVAL);
    approvals.saveAndFlush(new RunApproval(null, run.getId(), Instant.now()));
    return run;
  }

  private ResultActions startRun(User user, String projectId, String json) throws Exception {
    return mvc.perform(
        post(RUNS, projectId)
            .with(csrf())
            .with(signedInAs(user))
            .contentType("application/json")
            .content(json));
  }

  private ResultActions decide(User caller, GenerationRun run, String json) throws Exception {
    return mvc.perform(
        post(APPROVAL, run.getId())
            .with(csrf())
            .with(signedInAs(caller))
            .contentType("application/json")
            .content(json));
  }

  private ResultActions changeRole(User caller, Organization org, User target, String role)
      throws Exception {
    return mvc.perform(
        patch(MEMBER, org.getId(), target.getId())
            .with(csrf())
            .with(signedInAs(caller))
            .contentType("application/json")
            .content("{\"role\":\"" + role + "\"}"));
  }

  /** A signed push to the project's default branch that changes its spec, as GitHub sends it. */
  private ResultActions deliverPush(Project project) throws Exception {
    String payload =
        JSON.writeValueAsString(
            Map.of(
                "ref", "refs/heads/main",
                "repository", Map.of("full_name", project.getRepoFullName()),
                "commits",
                    List.of(
                        Map.of(
                            "added", List.of(),
                            "modified", List.of(SPEC_PATH),
                            "removed", List.of()))));
    byte[] body = payload.getBytes(StandardCharsets.UTF_8);
    return mvc.perform(
        post(WEBHOOK)
            .header("X-GitHub-Event", "push")
            .header("X-GitHub-Delivery", UUID.randomUUID().toString())
            .header("X-Hub-Signature-256", sign(WEBHOOK_SECRET, body))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  /** GitHub's X-Hub-Signature-256: {@code sha256=} and the hex HMAC-SHA256 of the raw body. */
  private static String sign(String secret, byte[] body) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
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
