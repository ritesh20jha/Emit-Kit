package dev.emitkit.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.api.auth.TokenAuthentication.TokenPrincipal;
import dev.emitkit.api.tokens.TokenScope;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TokenAuthenticationTest {

  @Test
  void principalScopes_areACopyThatCannotChange() {
    Set<TokenScope> source = new HashSet<>(Set.of(TokenScope.RUNS_READ));
    TokenPrincipal principal = new TokenPrincipal("01TOKEN", "01ORG", source);

    source.add(TokenScope.SPECS_WRITE);

    assertThat(principal.scopes()).containsExactly(TokenScope.RUNS_READ);
    assertThatThrownBy(() -> principal.scopes().add(TokenScope.SPECS_WRITE))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void credentials_areEmpty_andNameIsTokenId() {
    TokenAuthentication auth =
        new TokenAuthentication(new TokenPrincipal("01TOKEN", "01ORG", Set.of()));

    assertThat(auth.getCredentials()).isEqualTo("");
    assertThat(auth.getName()).isEqualTo("01TOKEN");
    assertThat(auth.isAuthenticated()).isTrue();
  }

  @Test
  void authorities_areRoleTokenOnly() {
    TokenAuthentication auth =
        new TokenAuthentication(new TokenPrincipal("01TOKEN", "01ORG", Set.of()));

    assertThat(auth.getAuthorities()).extracting("authority").containsExactly("ROLE_TOKEN");
  }
}
