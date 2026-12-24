package dev.emitkit.api.publishing;

import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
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
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PUB-02 task 2: the publish target endpoints. A target binds one generator of a spec source to a
 * credential. The PUT replaces the project's whole set in one transaction. Behind {@code
 * DIRECT_PUBLISH}; GET needs PROJECT_VIEW, PUT needs CONFIG_EDIT (ADMIN only). Every test works on
 * a fresh organization and project, so rows are selected by their ids.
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
class PUB02TargetsIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TARGETS = "/api/v1/projects/{id}/publish-targets";
  private static final String PROJECT_NOT_FOUND = "project not found";
  private static final String SOURCE_NOT_FOUND = "spec source not found";

  /** Upper bound on every wait in the concurrency tests. Reaching it fails the test. */
  private static final long WAIT_SECONDS = 15;

  private static final String CREDENTIAL_UNKNOWN =
      "targets[0].credentialId does not name a publish credential of this organization";

  /** A (spec source, generator) pair, for checking the response order. */
  private record Key(String sourceId, PublishGenerator generator) {}

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private SpecSourceRepository sources;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository runs;
  @Autowired private PublishCredentialRepository credentials;
  @Autowired private ProjectPublishTargetRepository targets;
  @Autowired private PublishJobRecordRepository jobs;
  @Autowired private PlatformTransactionManager transactions;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(DIRECT_PUBLISH, true);
  }

  /** A fresh organization with one admin, one editor and one viewer. */
  private record Fixture(Organization org, User admin, User editor, User viewer) {}

  private Fixture newOrg() {
    String slug = "pub02" + lower(Ids.newUlid());
    Organization org =
        organizations.save(new Organization(null, null, slug, slug, slug, false, null));
    User admin = user();
    User editor = user();
    User viewer = user();
    orgMembers.save(new OrgMember(org.getId(), admin.getId(), ADMIN, RoleSource.SYNC));
    orgMembers.save(new OrgMember(org.getId(), editor.getId(), EDITOR, RoleSource.SYNC));
    orgMembers.save(new OrgMember(org.getId(), viewer.getId(), VIEWER, RoleSource.SYNC));
    return new Fixture(org, admin, editor, viewer);
  }

  private User user() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    String login = "u" + lower(Ids.newUlid());
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/" + login));
  }

  private Project newProject(Fixture f) {
    return projects.save(
        new Project(
            null,
            f.org().getId(),
            "acme/" + lower(Ids.newUlid()),
            "openapi.yaml",
            "main",
            OutputMode.APPEND,
            f.admin().getId()));
  }

  /** The default source comes from the trigger that inserts the project row. */
  private String defaultSource(Project project) {
    return sources.findDefault(project.getId()).orElseThrow().getId();
  }

  private String extraSource(Project project) {
    return sources
        .save(
            new SpecSource(
                null,
                project.getId(),
                "Billing",
                "billing",
                SpecSourceKind.REPO_FILE,
                "billing.yaml",
                null))
        .getId();
  }

  private PublishCredential credential(Fixture f, PublishRegistry registry) {
    return credentials.save(
        new PublishCredential(
            null,
            f.org().getId(),
            registry,
            "cred-" + lower(Ids.newUlid()),
            "ciphertext-not-read-here",
            "{}",
            f.admin().getId()));
  }

  private ProjectPublishTarget target(
      Project project,
      String sourceId,
      PublishGenerator generator,
      String credentialId,
      PublishMode mode) {
    return targets.saveAndFlush(
        new ProjectPublishTarget(null, project.getId(), sourceId, generator, credentialId, mode));
  }

  /** A new run of the project, committed, so a job can reference it. */
  private GenerationRun newRun(Fixture f, Project project) {
    ProjectConfig config =
        configs
            .findLatest(project.getId())
            .orElseGet(() ->
                configs.saveAndFlush(
                    new ProjectConfig(
                        null,
                        project.getId(),
                        1,
                        VersionStrategy.EMITKIT_MANAGED,
                        f.admin().getId())));
    return runs.saveAndFlush(
        new GenerationRun(
            null, project.getId(), config.getId(), RunTrigger.MANUAL, false, Instant.now()));
  }

  /** Gives the target one queued publish job, in a new run of the project. */
  private void addJob(Fixture f, Project project, ProjectPublishTarget target) {
    jobs.saveAndFlush(new PublishJobRecord(null, newRun(f, project).getId(), target.getId()));
  }

  // ---- read and replace --------------------------------------------------------------------

  @Test
  void putTargets_createsThenReplaces_keepsIdForSameKey() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    PublishCredential npm = credential(f, PublishRegistry.NPM);
    PublishCredential otherNpm = credential(f, PublishRegistry.NPM);

    MvcResult created =
        replace(p, f.admin(), body(entry(src, "TYPESCRIPT", npm.getId(), "ON_MERGE", true)))
            .andExpect(status().isOk())
            .andReturn();
    String id = json(created).get("targets").get(0).get("id").asString();

    replace(p, f.admin(), body(entry(src, "TYPESCRIPT", otherNpm.getId(), "MANUAL", false)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.targets[0].id").value(id))
        .andExpect(jsonPath("$.targets[0].credentialId").value(otherNpm.getId()))
        .andExpect(jsonPath("$.targets[0].mode").value("MANUAL"))
        .andExpect(jsonPath("$.targets[0].enabled").value(false));

    assertThat(rowCount(p)).isEqualTo(1);
    assertThat(rowOf(id).get("credential_id")).isEqualTo(otherNpm.getId());
  }

  @Test
  void putTargets_deletesRowsMissingFromBody() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    String pypi = credential(f, PublishRegistry.PYPI).getId();
    replace(
            p,
            f.admin(),
            body(
                entry(src, "TYPESCRIPT", npm, "ON_MERGE", true),
                entry(src, "PYTHON", pypi, "ON_MERGE", true)))
        .andExpect(status().isOk());
    assertThat(rowCount(p)).isEqualTo(2);

    replace(p, f.admin(), body(entry(src, "TYPESCRIPT", npm, "ON_MERGE", true)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.targets.length()").value(1))
        .andExpect(jsonPath("$.targets[0].generator").value("TYPESCRIPT"));

    assertThat(rowCount(p)).isEqualTo(1);
    assertThat(countWhere("generator = 'PYTHON'")).isZero();
  }

  @Test
  void getTargets_returnsRegistryField() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    replace(p, f.admin(), body(entry(src, "TYPESCRIPT", npm, "ON_MERGE", true)))
        .andExpect(status().isOk());

    readTargets(p, f.admin())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.targets[0].specSourceId").value(src))
        .andExpect(jsonPath("$.targets[0].generator").value("TYPESCRIPT"))
        .andExpect(jsonPath("$.targets[0].registry").value("NPM"))
        .andExpect(jsonPath("$.targets[0].credentialId").value(npm))
        .andExpect(jsonPath("$.targets[0].mode").value("ON_MERGE"))
        .andExpect(jsonPath("$.targets[0].enabled").value(true))
        .andExpect(jsonPath("$.targets[0].id").isNotEmpty());
  }

  @Test
  void responseOrder_isSpecSourceThenGeneratorOrder_onPutAndGet() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String a = defaultSource(p);
    String b = extraSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    String pypi = credential(f, PublishRegistry.PYPI).getId();
    String maven = credential(f, PublishRegistry.MAVEN_CENTRAL).getId();
    // Sent out of order: the response must follow the sort, not the request.
    List<Key> sent =
        List.of(
            new Key(b, PublishGenerator.PYTHON),
            new Key(a, PublishGenerator.KOTLIN),
            new Key(a, PublishGenerator.TYPESCRIPT),
            new Key(b, PublishGenerator.JAVA),
            new Key(a, PublishGenerator.PYTHON));
    JsonNode fromPut =
        json(
            replace(
                    p,
                    f.admin(),
                    body(
                        entry(b, "PYTHON", pypi, "ON_MERGE", true),
                        entry(a, "KOTLIN", maven, "MANUAL", true),
                        entry(a, "TYPESCRIPT", npm, "ON_MERGE", true),
                        entry(b, "JAVA", maven, "ON_MERGE", true),
                        entry(a, "PYTHON", pypi, "ON_MERGE", true)))
                .andExpect(status().isOk())
                .andReturn());

    List<Key> expected =
        sent.stream()
            .sorted(
                Comparator.comparing(Key::sourceId).thenComparingInt(k -> k.generator().ordinal()))
            .toList();
    assertOrder(fromPut, expected);
    assertOrder(json(readTargets(p, f.admin()).andReturn()), expected);
  }

  @Test
  void targetResponses_matchTheGetAfterPut() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    String body = body(entry(src, "TYPESCRIPT", npm, "ON_MERGE", true));

    JsonNode fromPut = json(replace(p, f.admin(), body).andReturn());
    JsonNode fromGet = json(readTargets(p, f.admin()).andReturn());

    assertThat(fromPut).isEqualTo(fromGet);
  }

  // ---- removal, jobs and ids -------------------------------------------------------------

  @Test
  void removingTargetWithJobs_disablesInsteadOfDeleting() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    PublishCredential npm = credential(f, PublishRegistry.NPM);
    ProjectPublishTarget t =
        target(p, src, PublishGenerator.TYPESCRIPT, npm.getId(), PublishMode.MANUAL);
    addJob(f, p, t);

    replace(p, f.admin(), body())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.targets.length()").value(1))
        .andExpect(jsonPath("$.targets[0].id").value(t.getId()))
        .andExpect(jsonPath("$.targets[0].enabled").value(false))
        .andExpect(jsonPath("$.targets[0].mode").value("MANUAL"))
        .andExpect(jsonPath("$.targets[0].credentialId").value(npm.getId()));

    readTargets(p, f.admin()).andExpect(jsonPath("$.targets[0].enabled").value(false));
    assertThat(rowOf(t.getId()).get("enabled")).isEqualTo(false);
    assertThat(jobCount(t.getId())).isEqualTo(1);
  }

  @Test
  void removingTargetWithoutJobs_deletesRow() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    ProjectPublishTarget t = target(p, src, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);

    replace(p, f.admin(), body())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.targets.length()").value(0));

    assertThat(rowCount(p)).isZero();
    assertThat(rowOf(t.getId())).isNull();
  }

  @Test
  void sameSourceAndGenerator_reAddedAfterDisable_reusesId() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    String npm2 = credential(f, PublishRegistry.NPM).getId();
    ProjectPublishTarget t = target(p, src, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);
    addJob(f, p, t);
    replace(p, f.admin(), body()).andExpect(status().isOk());

    replace(p, f.admin(), body(entry(src, "TYPESCRIPT", npm2, "MANUAL", true)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.targets.length()").value(1))
        .andExpect(jsonPath("$.targets[0].id").value(t.getId()))
        .andExpect(jsonPath("$.targets[0].enabled").value(true))
        .andExpect(jsonPath("$.targets[0].credentialId").value(npm2));

    assertThat(rowCount(p)).isEqualTo(1);
  }

  // ---- validation: every rejected request changes nothing ----------------------------------

  @Test
  void credentialRegistryMismatch_400() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String pypi = credential(f, PublishRegistry.PYPI).getId();

    replace(p, f.admin(), body(entry(src, "TYPESCRIPT", pypi, "ON_MERGE", true)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(
            jsonPath("$.detail")
                .value(
                    "targets[0].credentialId registry PYPI does not match generator TYPESCRIPT"
                        + " (NPM)"));
    assertThat(rowCount(p)).isZero();
  }

  @Test
  void credentialOfOtherOrg_400_sameAsUnknown() throws Exception {
    Fixture f = newOrg();
    Fixture other = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String foreign = credential(other, PublishRegistry.NPM).getId();

    String foreignDetail =
        detailOf(replace(p, f.admin(), body(entry(src, "TYPESCRIPT", foreign, "ON_MERGE", true))));
    String unknownDetail =
        detailOf(
            replace(p, f.admin(), body(entry(src, "TYPESCRIPT", Ids.newUlid(), "ON_MERGE", true))));

    assertThat(foreignDetail).isEqualTo(CREDENTIAL_UNKNOWN);
    assertThat(unknownDetail).isEqualTo(foreignDetail);
    assertThat(rowCount(p)).isZero();
  }

  @Test
  void specSourceOfOtherProject_404_sameAsUnknown() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    Project elsewhere = newProject(f);
    String npm = credential(f, PublishRegistry.NPM).getId();

    replace(
            p,
            f.admin(),
            body(entry(defaultSource(elsewhere), "TYPESCRIPT", npm, "ON_MERGE", true)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value(SOURCE_NOT_FOUND));
    replace(p, f.admin(), body(entry(Ids.newUlid(), "TYPESCRIPT", npm, "ON_MERGE", true)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(SOURCE_NOT_FOUND));
    assertThat(rowCount(p)).isZero();
  }

  @Test
  void duplicateGeneratorInBody_400() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();

    replace(
            p,
            f.admin(),
            body(
                entry(src, "TYPESCRIPT", npm, "ON_MERGE", true),
                entry(src, "TYPESCRIPT", npm, "MANUAL", false)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value("duplicate target for a spec source and generator"));
    assertThat(rowCount(p)).isZero();
  }

  @Test
  void credentialIdUnknown_400() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);

    replace(p, f.admin(), body(entry(src, "TYPESCRIPT", Ids.newUlid(), "ON_MERGE", true)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value(CREDENTIAL_UNKNOWN));
    assertThat(rowCount(p)).isZero();
  }

  @Test
  void unknownModeOrGenerator_400() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();

    replace(p, f.admin(), body(entry(src, "TYPESCRIPT", npm, "AUTO", true)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    replace(p, f.admin(), body(entry(src, "RUBY", npm, "ON_MERGE", true)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(rowCount(p)).isZero();
  }

  @Test
  void malformedBody_400_namesTheField() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();

    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("specSourceId", quote(src));
    fields.put("generator", quote("TYPESCRIPT"));
    fields.put("credentialId", quote(npm));
    fields.put("mode", quote("ON_MERGE"));
    fields.put("enabled", "true");

    Map<String, String> expected = new LinkedHashMap<>();
    expected.put("{}", "targets is required");
    expected.put("{\"targets\":null}", "targets is required");
    expected.put("{\"targets\":[null]}", "targets[0] is required");
    for (String field : fields.keySet()) {
      Map<String, String> copy = new LinkedHashMap<>(fields);
      copy.put(field, "null");
      expected.put("{\"targets\":[" + object(copy) + "]}", "targets[0]." + field + " is required");
    }
    Map<String, String> blankSource = new LinkedHashMap<>(fields);
    blankSource.put("specSourceId", "\"  \"");
    expected.put(
        "{\"targets\":[" + object(blankSource) + "]}", "targets[0].specSourceId is required");

    for (Map.Entry<String, String> bad : expected.entrySet()) {
      replace(p, f.admin(), bad.getKey())
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
          .andExpect(jsonPath("$.detail").value(bad.getValue()));
    }
    assertThat(rowCount(p)).isZero();
  }

  @Test
  void badEntryAnywhere_changesNothing() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    String pypi = credential(f, PublishRegistry.PYPI).getId();
    ProjectPublishTarget ts =
        target(p, src, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);
    ProjectPublishTarget py = target(p, src, PublishGenerator.PYTHON, pypi, PublishMode.ON_MERGE);

    // A valid TYPESCRIPT edit and a JAVA entry whose credential is an NPM one. The PYTHON row is
    // left out, so it would be removed; the refused request must leave it in place.
    replace(
            p,
            f.admin(),
            body(
                entry(src, "TYPESCRIPT", npm, "MANUAL", true),
                entry(src, "JAVA", npm, "ON_MERGE", true)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(rowOf(ts.getId()).get("mode")).isEqualTo("ON_MERGE");
    assertThat(rowOf(py.getId())).isNotNull();
    assertThat(rowCount(p)).isEqualTo(2);
  }

  // ---- concurrency -------------------------------------------------------------------------

  @Test
  void jobInsertRacingRemoval_waitsAndKeepsTheJob() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    ProjectPublishTarget t = target(p, src, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);
    GenerationRun run = newRun(f, p);
    CountDownLatch inserted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      // Transaction A inserts a publish job for the target and stays open until released.
      Future<?> jobTx =
          pool.submit(() ->
              new TransactionTemplate(transactions)
                  .executeWithoutResult(status -> {
                    jobs.saveAndFlush(new PublishJobRecord(null, run.getId(), t.getId()));
                    inserted.countDown();
                    await(commit);
                  }));
      await(inserted);
      // The PUT removes the target. It must wait for A rather than delete the target under it.
      Future<MvcResult> put = pool.submit(() -> replace(p, f.admin(), body()).andReturn());
      awaitWaitingOn("project_publish_targets");
      assertThat(put.isDone()).isFalse();

      commit.countDown();
      jobTx.get(WAIT_SECONDS, TimeUnit.SECONDS);
      MvcResult result = put.get(WAIT_SECONDS, TimeUnit.SECONDS);

      assertThat(result.getResponse().getStatus()).isEqualTo(200);
      JsonNode body = json(result);
      assertThat(body.get("targets").size()).isEqualTo(1);
      assertThat(body.get("targets").get(0).get("id").asString()).isEqualTo(t.getId());
      assertThat(body.get("targets").get(0).get("enabled").asBoolean()).isFalse();
    } finally {
      commit.countDown();
      shutdown(pool);
    }
    assertThat(rowOf(t.getId()).get("enabled")).isEqualTo(false);
    assertThat(jobCount(t.getId())).isEqualTo(1);
  }

  @Test
  void concurrentPut_waitsForTheProjectLock() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> holder =
          pool.submit(() ->
              new TransactionTemplate(transactions)
                  .executeWithoutResult(status -> {
                    projects.findByIdForUpdate(p.getId());
                    locked.countDown();
                    await(release);
                  }));
      await(locked);
      Future<MvcResult> put = pool.submit(() -> replace(p, f.admin(), body()).andReturn());
      awaitWaitingOn("from projects");
      assertThat(put.isDone()).isFalse();

      release.countDown();
      holder.get(WAIT_SECONDS, TimeUnit.SECONDS);
      assertThat(put.get(WAIT_SECONDS, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
    } finally {
      release.countDown();
      shutdown(pool);
    }
  }

  @Test
  void sourceDeletedByConcurrentRequest_putWaitsThen404AndKeepsOtherRows() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String defaultSrc = defaultSource(p);
    String extra = extraSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    String maven = credential(f, PublishRegistry.MAVEN_CENTRAL).getId();
    ProjectPublishTarget keep =
        target(p, defaultSrc, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);
    target(p, extra, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);
    CountDownLatch deleted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      // Transaction A locks the extra source and deletes it, as SpecSourceService.delete does.
      // The delete cascades to the source's target. A stays open until released.
      Future<?> deleter =
          pool.submit(() ->
              new TransactionTemplate(transactions)
                  .executeWithoutResult(status -> {
                    jdbc.queryForList(
                        "SELECT id FROM spec_sources WHERE id = ? FOR UPDATE", String.class, extra);
                    jdbc.update("DELETE FROM spec_sources WHERE id = ?", extra);
                    deleted.countDown();
                    await(commit);
                  }));
      await(deleted);
      // The PUT names the source and adds a target to it. It must wait for A, then report the
      // source as gone rather than fail on the foreign key.
      Future<MvcResult> put =
          pool.submit(() ->
              replace(
                      p,
                      f.admin(),
                      body(
                          entry(defaultSrc, "TYPESCRIPT", npm, "ON_MERGE", true),
                          entry(extra, "JAVA", maven, "ON_MERGE", true)))
                  .andReturn());
      awaitWaitingOn("spec_sources", "project_publish_targets");
      assertThat(put.isDone()).isFalse();

      commit.countDown();
      deleter.get(WAIT_SECONDS, TimeUnit.SECONDS);
      MvcResult result = put.get(WAIT_SECONDS, TimeUnit.SECONDS);

      assertThat(result.getResponse().getStatus()).isEqualTo(404);
      assertThat(json(result).get("detail").asString()).isEqualTo(SOURCE_NOT_FOUND);
    } finally {
      commit.countDown();
      shutdown(pool);
    }
    assertThat(rowCount(p)).isEqualTo(1);
    assertThat(rowOf(keep.getId()).get("mode")).isEqualTo("ON_MERGE");
    assertThat(rowOf(keep.getId()).get("enabled")).isEqualTo(true);
    assertThat(rowOf(keep.getId()).get("credential_id")).isEqualTo(npm);
  }

  @Test
  void credentialDeletedByConcurrentRequest_409AndRollsBack() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    String pypi = credential(f, PublishRegistry.PYPI).getId();
    ProjectPublishTarget ts =
        target(p, src, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);
    CountDownLatch deleted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      // Transaction A deletes the PYPI credential and stays open until released.
      Future<?> deleter =
          pool.submit(() ->
              new TransactionTemplate(transactions)
                  .executeWithoutResult(status -> {
                    jdbc.update("DELETE FROM publish_credentials WHERE id = ?", pypi);
                    deleted.countDown();
                    await(commit);
                  }));
      await(deleted);
      // The PUT still sees the credential, so its checks pass. It updates the TYPESCRIPT row,
      // then inserts a PYTHON row that references the credential, and blocks on the foreign key.
      Future<MvcResult> put =
          pool.submit(() ->
              replace(
                      p,
                      f.admin(),
                      body(
                          entry(src, "TYPESCRIPT", npm, "MANUAL", true),
                          entry(src, "PYTHON", pypi, "ON_MERGE", true)))
                  .andReturn());
      awaitWaitingOn("project_publish_targets");
      assertThat(put.isDone()).isFalse();

      commit.countDown();
      deleter.get(WAIT_SECONDS, TimeUnit.SECONDS);
      MvcResult result = put.get(WAIT_SECONDS, TimeUnit.SECONDS);

      assertThat(result.getResponse().getStatus()).isEqualTo(409);
      assertThat(json(result).get("code").asString()).isEqualTo("CONFLICT");
    } finally {
      commit.countDown();
      shutdown(pool);
    }
    // Nothing from the failed request is kept: the TYPESCRIPT row is as it was, no PYTHON row.
    assertThat(rowOf(ts.getId()).get("mode")).isEqualTo("ON_MERGE");
    assertThat(rowCount(p)).isEqualTo(1);
  }

  // ---- authorization, flag and isolation ---------------------------------------------------

  @Test
  void memberWithoutConfigEdit_getsButCannotReplace() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();
    ProjectPublishTarget t = target(p, src, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);

    for (User user : List.of(f.editor(), f.viewer())) {
      readTargets(p, user)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.targets[0].id").value(t.getId()));
      replace(p, user, body())
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }
    assertThat(rowOf(t.getId())).isNotNull();
  }

  @Test
  void flagOff_404() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    flags.set(DIRECT_PUBLISH, false);

    for (User user : List.of(f.admin(), f.editor())) {
      readTargets(p, user)
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.detail").value(PROJECT_NOT_FOUND));
      replace(p, user, body())
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.detail").value(PROJECT_NOT_FOUND));
    }
  }

  @Test
  void projectOfAnotherOrg_404() throws Exception {
    Fixture mine = newOrg();
    Fixture other = newOrg();
    Project theirs = newProject(other);
    String src = defaultSource(theirs);
    String npm = credential(other, PublishRegistry.NPM).getId();
    target(theirs, src, PublishGenerator.TYPESCRIPT, npm, PublishMode.ON_MERGE);

    readTargets(theirs, mine.admin())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value(PROJECT_NOT_FOUND));
    replace(theirs, mine.admin(), body())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(PROJECT_NOT_FOUND));
    assertThat(rowCount(theirs)).isEqualTo(1);
  }

  @Test
  void replaceWritesNoAuditRow() throws Exception {
    Fixture f = newOrg();
    Project p = newProject(f);
    String src = defaultSource(p);
    String npm = credential(f, PublishRegistry.NPM).getId();

    replace(p, f.admin(), body(entry(src, "TYPESCRIPT", npm, "ON_MERGE", true)))
        .andExpect(status().isOk());
    replace(p, f.admin(), body()).andExpect(status().isOk());

    assertThat(auditCount(f)).isZero();
  }

  // ---- helpers -----------------------------------------------------------------------------

  private ResultActions readTargets(Project project, User user) throws Exception {
    return mvc.perform(get(TARGETS, project.getId()).with(signedInAs(user)));
  }

  private ResultActions replace(Project project, User user, String body) throws Exception {
    return mvc.perform(
        put(TARGETS, project.getId())
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private static String body(String... entries) {
    return "{\"targets\":[" + String.join(",", entries) + "]}";
  }

  private static String entry(
      String sourceId, String generator, String credentialId, String mode, boolean enabled) {
    return "{\"specSourceId\":"
        + quote(sourceId)
        + ",\"generator\":"
        + quote(generator)
        + ",\"credentialId\":"
        + quote(credentialId)
        + ",\"mode\":"
        + quote(mode)
        + ",\"enabled\":"
        + enabled
        + "}";
  }

  private static String object(Map<String, String> fields) {
    List<String> pairs = new ArrayList<>();
    fields.forEach((name, value) -> pairs.add("\"" + name + "\":" + value));
    return "{" + String.join(",", pairs) + "}";
  }

  private static String quote(String value) {
    return "\"" + value + "\"";
  }

  private JsonNode json(MvcResult result) throws Exception {
    return JSON.readTree(result.getResponse().getContentAsString());
  }

  private String detailOf(ResultActions actions) throws Exception {
    MvcResult result = actions.andExpect(status().isBadRequest()).andReturn();
    return json(result).get("detail").asString();
  }

  /** Checks the array against the expected keys, in order. */
  private static void assertOrder(JsonNode response, List<Key> expected) {
    JsonNode array = response.get("targets");
    assertThat(array.size()).isEqualTo(expected.size());
    for (int i = 0; i < expected.size(); i++) {
      assertThat(array.get(i).get("specSourceId").asString()).isEqualTo(expected.get(i).sourceId());
      assertThat(array.get(i).get("generator").asString())
          .isEqualTo(expected.get(i).generator().name());
    }
  }

  private int rowCount(Project project) {
    return jdbc.queryForObject(
        "select count(*) from project_publish_targets where project_id = ?",
        Integer.class,
        project.getId());
  }

  private int countWhere(String predicate) {
    return jdbc.queryForObject(
        "select count(*) from project_publish_targets where " + predicate, Integer.class);
  }

  private Map<String, Object> rowOf(String id) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "select credential_id, mode, enabled from project_publish_targets where id = ?", id);
    return rows.isEmpty() ? null : rows.get(0);
  }

  private int jobCount(String targetId) {
    return jdbc.queryForObject(
        "select count(*) from publish_jobs where target_id = ?", Integer.class, targetId);
  }

  private int auditCount(Fixture f) {
    return jdbc.queryForObject(
        "select count(*) from audit_events where org_id = ?", Integer.class, f.org().getId());
  }

  /**
   * Waits, bounded, until a backend is blocked on a lock while it runs a statement on one of the
   * tables.
   */
  private void awaitWaitingOn(String... tables) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
    while (waitingOn(tables) == 0) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError(
            "no backend waited on " + List.of(tables) + " within " + WAIT_SECONDS + "s");
      }
      Thread.sleep(20);
    }
  }

  private int waitingOn(String... tables) {
    int total = 0;
    for (String table : tables) {
      total +=
          jdbc.queryForObject(
              "select count(*) from pg_stat_activity where wait_event_type = 'Lock'"
                  + " and query ilike ?",
              Integer.class,
              "%" + table + "%");
    }
    return total;
  }

  /** Waits for a latch with a bound. A timeout fails the test instead of hanging it. */
  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
        throw new IllegalStateException("latch not released within " + WAIT_SECONDS + "s");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static void shutdown(ExecutorService pool) {
    pool.shutdownNow();
    try {
      pool.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }

  private static String lower(String ulid) {
    return ulid.toLowerCase(Locale.ROOT);
  }
}
