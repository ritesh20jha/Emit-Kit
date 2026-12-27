package dev.emitkit.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.access.Membership;
import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.auth.TokenAuthentication.TokenPrincipal;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.tokens.TokenScope;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.OAuthAccountRepository;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.UserRepository;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.TestSecurityContextHolder;

/**
 * TOK-02 bearer token auth, at the service level: a token principal on the security context is
 * checked by {@link OrgAccessService} against its org and its scopes.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({RedisTestConfig.class, PostgresTestConfig.class, FlagTestSupport.class})
class TOK02BearerAuthIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final String TOKEN_ID = "01TOKENTOK02TESTTOKEN0001";

  @Autowired private OrgAccessService orgAccess;
  @Autowired private ProjectRepository projects;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OAuthAccountRepository oauth;
  @Autowired private UserRepository users;

  @BeforeEach
  void resetData() {
    projects.deleteAll();
    orgMembers.deleteAll();
    organizations.deleteAll();
    oauth.deleteAll();
    users.deleteAll();
  }

  @AfterEach
  void clearSecurityContext() {
    TestSecurityContextHolder.clearContext();
  }

  @Test
  void tokenForOwnOrg_requireGrantedPermission_returnsMembershipWithNullUser() {
    Organization acme = org("acme");
    signIn(token(acme.getId(), TokenScope.RUNS_READ));

    Membership membership = orgAccess.require(acme.getId(), Permission.RUN_VIEW);

    assertThat(membership.orgId()).isEqualTo(acme.getId());
    assertThat(membership.userId()).isNull();
    assertThat(membership.role()).isNull();
  }

  @Test
  void tokenForOtherOrg_returns404() {
    Organization acme = org("acme");
    Organization beta = org("beta");
    signIn(token(acme.getId(), TokenScope.RUNS_READ));

    AppException thrown =
        catchThrowableOfType(
            () -> orgAccess.require(beta.getId(), Permission.RUN_VIEW), AppException.class);

    assertThat(thrown.code()).isEqualTo(ErrorCode.NOT_FOUND);
    assertThat(thrown.getMessage()).isEqualTo("organization not found");
  }

  @Test
  void missingScope_returns403() {
    Organization acme = org("acme");
    signIn(token(acme.getId(), TokenScope.RUNS_READ));

    AppException thrown =
        catchThrowableOfType(
            () -> orgAccess.require(acme.getId(), Permission.RUN_TRIGGER), AppException.class);

    assertThat(thrown.code()).isEqualTo(ErrorCode.FORBIDDEN);
    assertThat(thrown.getMessage()).isEqualTo("token scope does not allow RUN_TRIGGER");
  }

  @Test
  void tokenWithEveryScope_stillCannotReachOrgView() {
    Organization acme = org("acme");
    signIn(token(acme.getId(), TokenScope.values()));

    AppException thrown =
        catchThrowableOfType(
            () -> orgAccess.require(acme.getId(), Permission.ORG_VIEW), AppException.class);

    assertThat(thrown.code()).isEqualTo(ErrorCode.FORBIDDEN);
  }

  private static void signIn(TokenAuthentication authentication) {
    TestSecurityContextHolder.setAuthentication(authentication);
  }

  private static TokenAuthentication token(String orgId, TokenScope... scopes) {
    return new TokenAuthentication(new TokenPrincipal(TOKEN_ID, orgId, Set.of(scopes)));
  }

  private Organization org(String slug) {
    return organizations.save(new Organization(null, null, "vcs-" + slug, slug, slug, false, null));
  }
}
