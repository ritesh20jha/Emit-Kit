package dev.emitkit.api.notifications;

import static dev.emitkit.common.flags.FeatureFlag.NOTIFICATIONS;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.auth.TokenAuthentication;
import dev.emitkit.api.auth.TokenAuthentication.TokenPrincipal;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.api.tokens.TokenScope;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationMuteRepository;
import dev.emitkit.domain.NotificationRule;
import dev.emitkit.domain.NotificationRuleRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * NTF-03 task 3: the event-to-channel rules of an org, the per-user project email mutes, and the
 * {@code emailMuted} flag on a project. Behind {@code NOTIFICATIONS}. Rules need {@code
 * MEMBER_ROLE_EDIT} (ADMIN only); mutes need {@code RUN_VIEW} on the project. Each test works on a
 * fresh organization, because projects and organizations are never deleted here.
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
class NTF03RulesMutesIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String RULES = "/api/v1/orgs/{orgId}/notification-rules";
  private static final String CHANNELS = "/api/v1/orgs/{orgId}/notification-channels";
  private static final String MUTE = "/api/v1/me/notification-mutes/{projectId}";
  private static final String PROJECT = "/api/v1/projects/{id}";
  private static final String SLACK_URL = "https://hooks.slack.com/services/T000/B000/xxxx";
  private static final int MAX_RULES = 500;

  @Autowired private MockMvc mvc;
  @Autowired private OrganizationRepository organizations;
  @Autowired private UserRepository users;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private NotificationRuleRepository rules;
  @Autowired private NotificationMuteRepository mutes;
  @Autowired private FlagSwitch flags;
  @Autowired private JdbcClient jdbc;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(NOTIFICATIONS, true);
  }

  // ---- rules: replace-all, validation and atomicity -----------------------------------------

  @Test
  void rulesPut_replacesAllInOneTransaction() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    Project p = newProject(t);

    putRules(t.orgId(), t.admin(), array(rule(NotificationEvent.RUN_FAILED, null, cid)))
        .andExpect(status().isOk());
    putRules(t.orgId(), t.admin(), array(rule(NotificationEvent.PR_OPENED, p.getId(), cid)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].event").value("PR_OPENED"))
        .andExpect(jsonPath("$[0].projectId").value(p.getId()))
        .andExpect(jsonPath("$[0].channelId").value(cid));

    assertThat(tuples(listRules(t, t.admin())))
        .containsExactly("PR_OPENED|" + p.getId() + "|" + cid);
    assertThat(ruleCount(t.orgId())).isEqualTo(1);
  }

  @Test
  void rulesPut_samePutTwice_200Both() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    Project p = newProject(t);
    String body =
        array(
            rule(NotificationEvent.RUN_FAILED, null, cid),
            rule(NotificationEvent.PUBLISH_FAILED, p.getId(), cid));

    putRules(t.orgId(), t.admin(), body).andExpect(status().isOk());
    putRules(t.orgId(), t.admin(), body).andExpect(status().isOk());

    assertThat(tuples(listRules(t, t.admin())))
        .containsExactlyInAnyOrder(
            "RUN_FAILED|null|" + cid, "PUBLISH_FAILED|" + p.getId() + "|" + cid);
    assertThat(ruleCount(t.orgId())).isEqualTo(2);
  }

  @Test
  void rulesPut_channelFromOtherOrg_400_andNothingSaved() throws Exception {
    Team mine = newTeam();
    Team other = newTeam();
    String mineCid = newChannel(mine);
    String foreignCid = newChannel(other);
    putRules(mine.orgId(), mine.admin(), array(rule(NotificationEvent.RUN_FAILED, null, mineCid)))
        .andExpect(status().isOk());

    putRules(
            mine.orgId(),
            mine.admin(),
            array(
                rule(NotificationEvent.PR_OPENED, null, mineCid),
                rule(NotificationEvent.RUN_FAILED, null, foreignCid)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(tuples(listRules(mine, mine.admin()))).containsExactly("RUN_FAILED|null|" + mineCid);
  }

  @Test
  void rulesPut_duplicateTuple_400() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);

    putRules(
            t.orgId(),
            t.admin(),
            array(
                rule(NotificationEvent.RUN_FAILED, null, cid),
                rule(NotificationEvent.RUN_FAILED, null, cid)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(ruleCount(t.orgId())).isZero();
  }

  @Test
  void rulesPut_moreThan500_400() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    String oneRule = rule(NotificationEvent.RUN_FAILED, null, cid);
    List<String> items = new ArrayList<>();
    for (int i = 0; i <= MAX_RULES; i++) {
      items.add(oneRule);
    }

    putRules(t.orgId(), t.admin(), array(items.toArray(String[]::new)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(ruleCount(t.orgId())).isZero();
  }

  @Test
  void rulesPut_badElements_400_neverServerError() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    List<String> bodies =
        List.of(
            "[null]",
            "[" + rule(NotificationEvent.RUN_FAILED, null, cid) + ",null]",
            "[{\"projectId\":null,\"channelId\":\"" + cid + "\"}]",
            "[{\"event\":\"RUN_FAILED\",\"projectId\":null}]",
            "[{\"event\":\"NOT_AN_EVENT\",\"projectId\":null,\"channelId\":\"" + cid + "\"}]",
            "null");

    for (String body : bodies) {
      putRules(t.orgId(), t.admin(), body)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(ruleCount(t.orgId())).isZero();
  }

  @Test
  void rulesPut_projectOfOtherOrgOrDeleted_400() throws Exception {
    Team t = newTeam();
    Team other = newTeam();
    String cid = newChannel(t);
    Project foreign = newProject(other);
    Project deleted = newProject(t);
    softDelete(deleted.getId());

    for (String projectId : List.of(foreign.getId(), deleted.getId())) {
      putRules(t.orgId(), t.admin(), array(rule(NotificationEvent.RUN_FAILED, projectId, cid)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    assertThat(ruleCount(t.orgId())).isZero();
  }

  @Test
  void rulesPut_deletedChannel_400() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    mvc.perform(
            delete(CHANNELS + "/{cid}", t.orgId(), cid).with(csrf()).with(signedInAs(t.admin())))
        .andExpect(status().isNoContent());

    putRules(t.orgId(), t.admin(), array(rule(NotificationEvent.RUN_FAILED, null, cid)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void rulesPut_concurrentRequests_neitherMergesNorFails() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    String first = array(rule(NotificationEvent.RUN_FAILED, null, cid));
    String second =
        array(
            rule(NotificationEvent.PR_OPENED, null, cid),
            rule(NotificationEvent.RELEASE_TAGGED, null, cid));

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> results = new ArrayList<>();
      for (String body : List.of(first, second)) {
        results.add(
            pool.submit(
                (Callable<Integer>)
                    () -> {
                      start.await();
                      return putRules(t.orgId(), t.admin(), body)
                          .andReturn()
                          .getResponse()
                          .getStatus();
                    }));
      }
      start.countDown();
      for (Future<Integer> result : results) {
        assertThat(result.get(60, TimeUnit.SECONDS)).isEqualTo(200);
      }
    } finally {
      pool.shutdownNow();
    }

    List<String> stored = tuples(listRules(t, t.admin()));
    boolean firstWon = stored.equals(List.of("RUN_FAILED|null|" + cid));
    boolean secondWon =
        Set.copyOf(stored).equals(Set.of("PR_OPENED|null|" + cid, "RELEASE_TAGGED|null|" + cid));
    assertThat(firstWon || secondWon).as("stored rules %s", stored).isTrue();
  }

  @Test
  void rulesPut_nonAdmin_403_andFlagOff_404() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    String body = array(rule(NotificationEvent.RUN_FAILED, null, cid));

    for (User user : List.of(t.editor(), t.viewer())) {
      putRules(t.orgId(), user, body).andExpect(status().isForbidden());
      listRules(t, user).andExpect(status().isForbidden());
    }
    flags.set(NOTIFICATIONS, false);
    putRules(t.orgId(), t.admin(), body)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    assertThat(ruleCount(t.orgId())).isZero();
  }

  @Test
  void rulesGet_andRulesPut_returnRulesOrderedById() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    // Saved in descending id order, so insertion order alone would not give the id order.
    rules.save(
        new NotificationRule(
            "R000000000000000000000003", t.orgId(), null, NotificationEvent.PUBLISH_FAILED, cid));
    rules.save(
        new NotificationRule(
            "R000000000000000000000002", t.orgId(), null, NotificationEvent.PR_OPENED, cid));
    rules.save(
        new NotificationRule(
            "R000000000000000000000001", t.orgId(), null, NotificationEvent.RUN_FAILED, cid));

    List<String> byId =
        List.of("RUN_FAILED|null|" + cid, "PR_OPENED|null|" + cid, "PUBLISH_FAILED|null|" + cid);
    assertThat(tuples(listRules(t, t.admin()))).containsExactlyElementsOf(byId);

    String put =
        putRules(
                t.orgId(),
                t.admin(),
                listRules(t, t.admin()).andReturn().getResponse().getContentAsString())
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(tuples(put)).containsExactlyElementsOf(tuplesOrderedById(t.orgId()));
    assertThat(tuples(listRules(t, t.admin())))
        .containsExactlyElementsOf(tuplesOrderedById(t.orgId()));
  }

  // ---- rules: listing -----------------------------------------------------------------------

  @Test
  void rulesGet_returnsSavedListWithNullProjectForAllProjects() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    putRules(t.orgId(), t.admin(), array(rule(NotificationEvent.RUN_FAILED, null, cid)))
        .andExpect(status().isOk());

    listRules(t, t.admin())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].event").value("RUN_FAILED"))
        .andExpect(jsonPath("$[0].projectId").value((Object) null))
        .andExpect(jsonPath("$[0].channelId").value(cid));
  }

  @Test
  void rulesGet_omitsSoftDeletedProject_andPutOfGetResultIs200() throws Exception {
    Team t = newTeam();
    String cid = newChannel(t);
    Project live = newProject(t);
    Project gone = newProject(t);
    putRules(
            t.orgId(),
            t.admin(),
            array(
                rule(NotificationEvent.RUN_FAILED, live.getId(), cid),
                rule(NotificationEvent.RUN_FAILED, gone.getId(), cid)))
        .andExpect(status().isOk());
    softDelete(gone.getId());

    String read =
        listRules(t, t.admin())
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(tuples(read)).containsExactly("RUN_FAILED|" + live.getId() + "|" + cid);

    putRules(t.orgId(), t.admin(), read).andExpect(status().isOk());
    assertThat(ruleCount(t.orgId())).isEqualTo(1);
  }

  // ---- mutes --------------------------------------------------------------------------------

  @Test
  void mutePut_then_projectDetailEmailMutedTrue() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);

    putMute(t.admin(), p.getId()).andExpect(status().isNoContent());

    getProject(t.admin(), p.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.emailMuted").value(true));
  }

  @Test
  void muteDelete_concurrentRequests_204Both_everyRound() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);

    // Two DELETEs of one mute race; the loser must not fail. Repeated so the race is reliably hit.
    for (int round = 0; round < 40; round++) {
      putMute(t.admin(), p.getId()).andExpect(status().isNoContent());
      ExecutorService pool = Executors.newFixedThreadPool(2);
      try {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
          results.add(
              pool.submit(
                  (Callable<Integer>)
                      () -> {
                        start.await();
                        return deleteMute(t.admin(), p.getId())
                            .andReturn()
                            .getResponse()
                            .getStatus();
                      }));
        }
        start.countDown();
        for (Future<Integer> result : results) {
          assertThat(result.get(60, TimeUnit.SECONDS)).as("round %s", round).isEqualTo(204);
        }
      } finally {
        pool.shutdownNow();
      }
      assertThat(muteCount(t.admin(), p.getId())).isZero();
    }
  }

  @Test
  void muteDelete_idempotent_204() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);

    putMute(t.admin(), p.getId()).andExpect(status().isNoContent());
    putMute(t.admin(), p.getId()).andExpect(status().isNoContent());
    deleteMute(t.admin(), p.getId()).andExpect(status().isNoContent());
    deleteMute(t.admin(), p.getId()).andExpect(status().isNoContent());

    assertThat(muteCount(t.admin(), p.getId())).isZero();
    getProject(t.admin(), p.getId()).andExpect(jsonPath("$.emailMuted").value(false));
  }

  @Test
  void mutePut_concurrentRequests_204Both_oneRow() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> results = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        results.add(
            pool.submit(
                (Callable<Integer>)
                    () -> {
                      start.await();
                      return putMute(t.admin(), p.getId()).andReturn().getResponse().getStatus();
                    }));
      }
      start.countDown();
      for (Future<Integer> result : results) {
        assertThat(result.get(60, TimeUnit.SECONDS)).isEqualTo(204);
      }
    } finally {
      pool.shutdownNow();
    }
    assertThat(muteCount(t.admin(), p.getId())).isEqualTo(1);
  }

  @Test
  void mute_withoutRunViewOnProject_403() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);
    // Every member role holds RUN_VIEW, so the 403 is reached with a token that does not.
    TokenPrincipal noRunView =
        new TokenPrincipal("01TOKEN", t.orgId(), Set.of(TokenScope.SPECS_READ));

    // The detail names the permission check, so the test fails if that check is removed.
    mvc.perform(
            put(MUTE, p.getId())
                .with(csrf())
                .with(authentication(new TokenAuthentication(noRunView))))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"))
        .andExpect(jsonPath("$.detail").value("token scope does not allow RUN_VIEW"));

    assertThat(muteCount(t.admin(), p.getId())).isZero();
  }

  @Test
  void mute_viewerMember_204_onPutAndDelete() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);

    putMute(t.viewer(), p.getId()).andExpect(status().isNoContent());
    assertThat(muteCount(t.viewer(), p.getId())).isEqualTo(1);
    deleteMute(t.viewer(), p.getId()).andExpect(status().isNoContent());
    assertThat(muteCount(t.viewer(), p.getId())).isZero();
  }

  @Test
  void mute_tokenPrincipalWithRunView_403() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);
    TokenPrincipal runs = new TokenPrincipal("01TOKEN", t.orgId(), Set.of(TokenScope.RUNS_READ));

    mvc.perform(
            put(MUTE, p.getId()).with(csrf()).with(authentication(new TokenAuthentication(runs))))
        .andExpect(status().isForbidden());
  }

  @Test
  void mute_projectOfOrgCallerIsNotIn_404() throws Exception {
    Team mine = newTeam();
    Team other = newTeam();
    Project theirs = newProject(other);

    putMute(mine.admin(), theirs.getId())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    assertThat(muteCount(other.admin(), theirs.getId())).isZero();
  }

  @Test
  void mute_softDeletedProject_404() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);
    softDelete(p.getId());

    putMute(t.admin(), p.getId()).andExpect(status().isNotFound());
  }

  @Test
  void mute_flagOnlyForThisOrg_allowlisted_204() throws Exception {
    Team allowed = newTeam();
    Team other = newTeam();
    Project allowedProject = newProject(allowed);
    Project otherProject = newProject(other);
    flags.allowOrgs(NOTIFICATIONS, allowed.orgId());

    putMute(allowed.admin(), allowedProject.getId()).andExpect(status().isNoContent());
    putMute(other.admin(), otherProject.getId()).andExpect(status().isNotFound());
  }

  @Test
  void mute_flagOff_404() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);
    putMute(t.admin(), p.getId()).andExpect(status().isNoContent());
    flags.set(NOTIFICATIONS, false);

    putMute(t.admin(), p.getId())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    deleteMute(t.admin(), p.getId()).andExpect(status().isNotFound());
    assertThat(muteCount(t.admin(), p.getId())).isEqualTo(1);
  }

  // ---- ProjectDetail.emailMuted -------------------------------------------------------------

  @Test
  void projectDetail_emailMutedIsPerUser() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);
    putMute(t.admin(), p.getId()).andExpect(status().isNoContent());

    getProject(t.admin(), p.getId()).andExpect(jsonPath("$.emailMuted").value(true));
    getProject(t.editor(), p.getId()).andExpect(jsonPath("$.emailMuted").value(false));
  }

  @Test
  void projectDetail_emailMutedFalse_whenFlagOff() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);
    putMute(t.admin(), p.getId()).andExpect(status().isNoContent());

    flags.set(NOTIFICATIONS, false);

    getProject(t.admin(), p.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.emailMuted").value(false));
  }

  @Test
  void projectDetail_emailMutedFalse_forTokenPrincipal() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);
    putMute(t.admin(), p.getId()).andExpect(status().isNoContent());
    TokenPrincipal runs = new TokenPrincipal("01TOKEN", t.orgId(), Set.of(TokenScope.RUNS_READ));

    mvc.perform(get(PROJECT, p.getId()).with(authentication(new TokenAuthentication(runs))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.emailMuted").value(false));
  }

  @Test
  void projectDetail_emailMutedIsRequiredBoolean_inContract() throws Exception {
    Team t = newTeam();
    Project p = newProject(t);

    JsonNode doc =
        json(mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
    JsonNode detail = doc.at("/components/schemas/ProjectDetail");
    assertThat(detail.at("/properties/emailMuted/type").asText()).isEqualTo("boolean");
    assertThat(detail.get("required")).anyMatch(n -> "emailMuted".equals(n.asText()));
    getProject(t.admin(), p.getId()).andExpect(jsonPath("$.emailMuted").value(false));
  }

  // ---- helpers ------------------------------------------------------------------------------

  private ResultActions putRules(String orgId, User user, String body) throws Exception {
    return mvc.perform(
        put(RULES, orgId)
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions listRules(Team t, User user) throws Exception {
    return mvc.perform(get(RULES, t.orgId()).with(signedInAs(user)));
  }

  private ResultActions putMute(User user, String projectId) throws Exception {
    return mvc.perform(put(MUTE, projectId).with(csrf()).with(signedInAs(user)));
  }

  private ResultActions deleteMute(User user, String projectId) throws Exception {
    return mvc.perform(delete(MUTE, projectId).with(csrf()).with(signedInAs(user)));
  }

  private ResultActions getProject(User user, String projectId) throws Exception {
    return mvc.perform(get(PROJECT, projectId).with(signedInAs(user)));
  }

  /** The rules of a GET response, one "event|projectId|channelId" string per rule. */
  private List<String> tuples(ResultActions result) throws Exception {
    return tuples(result.andReturn().getResponse().getContentAsString());
  }

  private static List<String> tuples(String body) {
    List<String> out = new ArrayList<>();
    json(body)
        .forEach(n ->
            out.add(
                n.get("event").asText()
                    + "|"
                    + (n.get("projectId").isNull() ? "null" : n.get("projectId").asText())
                    + "|"
                    + n.get("channelId").asText()));
    return out;
  }

  private static String rule(NotificationEvent event, String projectId, String channelId) {
    return "{\"event\":\""
        + event.name()
        + "\",\"projectId\":"
        + (projectId == null ? "null" : "\"" + projectId + "\"")
        + ",\"channelId\":\""
        + channelId
        + "\"}";
  }

  private static String array(String... items) {
    return "[" + String.join(",", items) + "]";
  }

  private static JsonNode json(String text) {
    return JSON.readTree(text);
  }

  private String newChannel(Team t) throws Exception {
    String body = "{\"kind\":\"SLACK\",\"name\":\"Release room\",\"target\":\"" + SLACK_URL + "\"}";
    String response =
        mvc.perform(
                post(CHANNELS, t.orgId())
                    .with(csrf())
                    .with(signedInAs(t.admin()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json(response).get("id").asText();
  }

  private int ruleCount(String orgId) {
    return jdbc.sql("select count(*) from notification_rules where org_id = :org")
        .param("org", orgId)
        .query(Integer.class)
        .single();
  }

  /** The org's rules as "event|projectId|channelId" strings, in ascending rule id order. */
  private List<String> tuplesOrderedById(String orgId) {
    List<Map<String, Object>> rows =
        jdbc.sql(
                "select id, event, channel_id, project_id from notification_rules where org_id = :org")
            .param("org", orgId)
            .query()
            .listOfRows();
    List<Map<String, Object>> sorted = new ArrayList<>(rows);
    sorted.sort(Comparator.comparing(row -> (String) row.get("id")));
    return sorted.stream()
        .map(row ->
            row.get("event")
                + "|"
                + (row.get("project_id") == null ? "null" : row.get("project_id"))
                + "|"
                + row.get("channel_id"))
        .toList();
  }

  private int muteCount(User user, String projectId) {
    return jdbc.sql(
            "select count(*) from notification_mutes where user_id = :user and project_id = :project")
        .param("user", user.getId())
        .param("project", projectId)
        .query(Integer.class)
        .single();
  }

  private void softDelete(String projectId) {
    jdbc.sql("update projects set deleted_at = now() where id = :id")
        .param("id", projectId)
        .update();
  }

  /** A fresh organization with one admin, one editor and one viewer. */
  private record Team(String orgId, User admin, User editor, User viewer) {}

  private Team newTeam() {
    String orgId = Ids.newUlid();
    organizations.save(
        new Organization(orgId, null, "vcs-" + orgId, "ntf03r-" + orgId, "Rules IT", false, null));
    User admin = newUser();
    User editor = newUser();
    User viewer = newUser();
    orgMembers.save(new OrgMember(orgId, admin.getId(), ADMIN, RoleSource.SYNC));
    orgMembers.save(new OrgMember(orgId, editor.getId(), EDITOR, RoleSource.SYNC));
    orgMembers.save(new OrgMember(orgId, viewer.getId(), VIEWER, RoleSource.SYNC));
    return new Team(orgId, admin, editor, viewer);
  }

  private Project newProject(Team t) {
    return projects.save(
        new Project(
            null,
            t.orgId(),
            "acme/" + Ids.newUlid().toLowerCase(Locale.ROOT),
            "openapi.yaml",
            "main",
            OutputMode.APPEND,
            t.admin().getId()));
  }

  private User newUser() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    String login = "ntf03r" + Ids.newUlid().toLowerCase(Locale.ROOT);
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/" + login));
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
