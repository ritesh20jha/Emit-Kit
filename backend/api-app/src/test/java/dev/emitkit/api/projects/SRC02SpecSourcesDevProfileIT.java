package dev.emitkit.api.projects;

import static dev.emitkit.common.flags.FeatureFlag.MULTI_SPEC;
import static dev.emitkit.common.flags.FeatureFlag.SPEC_URL;
import static dev.emitkit.domain.Role.ADMIN;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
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
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * SRC-02 (task 1), dev profile: the one case that differs from {@link SRC02SpecSourcesIT}. With the
 * {@code dev} profile active, a URL source may use {@code http}. A separate context, because the
 * profile is fixed per context (Ruling R3).
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class SRC02SpecSourcesDevProfileIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private FlagSwitch flags;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;

  private User octo;
  private Project project;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(MULTI_SPEC, true);
    flags.set(SPEC_URL, true);
    octo = users.save(new User(null, 1L, "octo", null, null, "https://avatars.example.com/u/1"));
    Organization acme =
        organizations.save(new Organization(null, null, "vcs-acme", "acme", "acme", false, null));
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
  }

  @Test
  void create_httpUrl_inDevProfile_isAccepted() throws Exception {
    mvc.perform(
            post("/api/v1/projects/{id}/spec-sources", project.getId())
                .with(csrf())
                .with(
                    authentication(
                        new OAuth2AuthenticationToken(
                            new EmitKitUser(octo.getId(), octo.getLogin()), List.of(), "github")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"name":"Local","slug":"local","kind":"URL","url":"http://localhost:9000/a.yaml"}
                    """))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.slug").value("local"))
        .andExpect(jsonPath("$.url").value("http://localhost:9000/a.yaml"));
  }
}
