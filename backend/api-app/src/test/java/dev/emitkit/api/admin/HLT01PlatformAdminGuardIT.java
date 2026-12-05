package dev.emitkit.api.admin;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * HLT-01: {@link PlatformAdmin} answers 404 to a signed-in user without the platform-admin flag and
 * lets a platform admin through. An anonymous request gets 401 before the guard. {@code /api/v1/me}
 * reports the flag. The guarded route is {@link ProbeController}.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class})
class HLT01PlatformAdminGuardIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String PROBE = "/api/v1/admin/probe";
  private static final String ME = "/api/v1/me";

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private JdbcClient jdbc;

  private User caller;
  private User admin;

  @BeforeEach
  void setUp() {
    users.deleteAll();
    caller =
        users.save(new User(null, 1, "caller", "Caller", null, "https://avatars.example.com/u/1"));
    admin = users.save(new User(null, 2, "ops", "Ops", null, "https://avatars.example.com/u/2"));
    // The app never writes this column; the runbook sets it by hand, so the test does too.
    jdbc.sql("UPDATE users SET is_platform_admin = true WHERE id = :id")
        .param("id", admin.getId())
        .update();
  }

  @Test
  void adminRoute_nonAdmin_returns404() throws Exception {
    mvc.perform(get(PROBE).with(signedInAs(caller)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void adminRoute_platformAdmin_passes() throws Exception {
    mvc.perform(get(PROBE).with(signedInAs(admin))).andExpect(status().isOk());
  }

  @Test
  void adminRoute_anonymous_returns401() throws Exception {
    mvc.perform(get(PROBE))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void me_exposesIsPlatformAdmin() throws Exception {
    mvc.perform(get(ME).with(signedInAs(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.isPlatformAdmin").value(true));
  }

  @Test
  void me_nonAdmin_isPlatformAdminFalse() throws Exception {
    mvc.perform(get(ME).with(signedInAs(caller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.isPlatformAdmin").value(false));
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }
}
