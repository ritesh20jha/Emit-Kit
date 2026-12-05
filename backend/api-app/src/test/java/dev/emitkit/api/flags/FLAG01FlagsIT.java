package dev.emitkit.api.flags;

import static dev.emitkit.common.flags.FeatureFlag.ANALYTICS;
import static dev.emitkit.common.flags.FeatureFlag.AUDIT_LOG;
import static dev.emitkit.common.flags.FeatureFlag.OPS_HEALTH;
import static dev.emitkit.domain.Role.VIEWER;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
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
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.domain.VersionStrategy;
import java.time.Instant;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * FLAG-01: {@link RequiresFlag} resolves the owning org from the route and answers 404 when the
 * flag is off for that org. The routes are the ones in {@link FlagTestController}.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class FLAG01FlagsIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String ORG = "/api/v1/test/flags/orgs/{orgId}";
  private static final String PROJECT = "/api/v1/test/flags/projects/{id}";
  private static final String RUN = "/api/v1/test/flags/runs/{runId}";
  private static final String GLOBAL = "/api/v1/test/flags/global";
  private static final String ME = "/api/v1/me";

  @Autowired private MockMvc mvc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;
  @Autowired private GenerationRunRepository generationRuns;
  @Autowired private OAuthAccountRepository oauth;

  private User caller;
  private Organization orgA;
  private Organization orgB;
  private Organization orgC;
  private Project projectInA;
  private GenerationRun runInA;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    generationRuns.deleteAllInBatch();
    configs.deleteAll();
    projects.deleteAll();
    orgMembers.deleteAll();
    organizations.deleteAll();
    oauth.deleteAll();
    users.deleteAll();

    caller =
        users.save(new User(null, 1, "caller", "Caller", null, "https://avatars.example.com/u/1"));
    orgA = organizations.save(new Organization(null, null, "vcs-a", "a", "a", false, null));
    orgB = organizations.save(new Organization(null, null, "vcs-b", "b", "b", false, null));
    // Not a member: Task 3's /me tests use it to check that a non-member learns nothing.
    orgC = organizations.save(new Organization(null, null, "vcs-c", "c", "c", false, null));
    orgMembers.save(new OrgMember(orgA.getId(), caller.getId(), VIEWER, RoleSource.SYNC));
    orgMembers.save(new OrgMember(orgB.getId(), caller.getId(), VIEWER, RoleSource.SYNC));

    projectInA =
        projects.save(
            new Project(
                null,
                orgA.getId(),
                "a/widgets",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                caller.getId()));
    ProjectConfig config =
        configs.save(
            new ProjectConfig(
                null, projectInA.getId(), 1, VersionStrategy.EMITKIT_MANAGED, caller.getId()));
    runInA =
        generationRuns.saveAndFlush(
            new GenerationRun(
                null,
                projectInA.getId(),
                config.getId(),
                RunTrigger.MANUAL,
                false,
                Instant.parse("2026-03-01T10:00:00Z")));
  }

  @Test
  void flagOff_returns404NotFoundProblem() throws Exception {
    mvc.perform(get(ORG, orgA.getId()).with(signedInAs(caller)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("organization not found"));
  }

  @Test
  void flagOn_passesThrough() throws Exception {
    flags.set(ANALYTICS, true);

    mvc.perform(get(ORG, orgA.getId()).with(signedInAs(caller))).andExpect(status().isOk());
  }

  @Test
  void orgRoute_allowlistUsesPathOrgId() throws Exception {
    flags.allowOrgs(ANALYTICS, orgA.getId());

    mvc.perform(get(ORG, orgA.getId()).with(signedInAs(caller))).andExpect(status().isOk());
    mvc.perform(get(ORG, orgB.getId()).with(signedInAs(caller)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void projectRoute_resolvesOrgFromProject() throws Exception {
    flags.allowOrgs(ANALYTICS, orgA.getId());
    mvc.perform(get(PROJECT, projectInA.getId()).with(signedInAs(caller)))
        .andExpect(status().isOk());

    flags.allowOrgs(ANALYTICS, orgB.getId());
    mvc.perform(get(PROJECT, projectInA.getId()).with(signedInAs(caller)))
        .andExpect(status().isNotFound());
  }

  @Test
  void runRoute_resolvesOrgFromRunsProject() throws Exception {
    flags.allowOrgs(ANALYTICS, orgA.getId());

    mvc.perform(get(RUN, runInA.getId()).with(signedInAs(caller))).andExpect(status().isOk());
  }

  @Test
  void unknownResourceId_returns404() throws Exception {
    flags.set(ANALYTICS, true);

    mvc.perform(get(PROJECT, "01NOPE").with(signedInAs(caller)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("project not found"));
  }

  /** A caller cannot tell a foreign project behind a flag from a project that does not exist. */
  @Test
  void flagOffAndMissingProject_identicalBodies() throws Exception {
    flags.allowOrgs(ANALYTICS, orgB.getId());

    mvc.perform(get(PROJECT, projectInA.getId()).with(signedInAs(caller)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("project not found"));
    mvc.perform(get(PROJECT, "01NOPE").with(signedInAs(caller)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("project not found"));
  }

  @Test
  void globalRoute_ignoresAllowlist() throws Exception {
    flags.allowOrgs(OPS_HEALTH, orgA.getId());
    mvc.perform(get(GLOBAL).with(signedInAs(caller))).andExpect(status().isNotFound());

    flags.set(OPS_HEALTH, true);
    mvc.perform(get(GLOBAL).with(signedInAs(caller))).andExpect(status().isOk());
  }

  @Test
  void me_withoutOrgId_returnsGlobalFlagsOnly() throws Exception {
    flags.set(ANALYTICS, true);
    flags.allowOrgs(AUDIT_LOG, orgA.getId());

    mvc.perform(get(ME).with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.features", contains("ANALYTICS")));
  }

  @Test
  void me_withMemberOrgId_includesAllowlisted() throws Exception {
    flags.set(ANALYTICS, true);
    flags.allowOrgs(AUDIT_LOG, orgA.getId());

    mvc.perform(get(ME).param("orgId", orgA.getId()).with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.features", contains("AUDIT_LOG", "ANALYTICS")));
  }

  @Test
  void me_withNonMemberOrgId_returnsGlobalOnly() throws Exception {
    flags.set(ANALYTICS, true);
    flags.allowOrgs(AUDIT_LOG, orgC.getId());

    mvc.perform(get(ME).param("orgId", orgC.getId()).with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.features", contains("ANALYTICS")));
  }

  @Test
  void me_allFlagsOff_featuresIsEmptyArray() throws Exception {
    mvc.perform(get(ME).with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.features", empty()));
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
