package dev.emitkit.gen.csharpsdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import dev.emitkit.spec.model.Server;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CSharpClientViewTest {

  private static SecurityScheme apiKey(String name, String in, String param) {
    return new SecurityScheme(name, Kind.API_KEY, in, param, null);
  }

  private static SecurityScheme http(String name, String scheme) {
    return new SecurityScheme(name, Kind.HTTP, null, null, scheme);
  }

  private static Map<String, SecurityScheme> schemes(SecurityScheme... list) {
    var map = new LinkedHashMap<String, SecurityScheme>();
    for (SecurityScheme scheme : list) {
      map.put(scheme.name(), scheme);
    }
    return map;
  }

  private static CSharpClientView.Credential credential(
      List<CSharpClientView.Credential> credentials, String scheme) {
    return credentials.stream().filter(c -> c.scheme().equals(scheme)).findFirst().orElseThrow();
  }

  @Test
  void sendableSchemesGetACredentialAndUnsendableOnesDoNot() {
    var credentials =
        CSharpClientView.credentials(
            schemes(
                http("bearer", "bearer"),
                http("mixedBearer", "Bearer"),
                new SecurityScheme("oauth", Kind.OAUTH2, null, null, null),
                new SecurityScheme("oidc", Kind.OPENID_CONNECT, null, null, null),
                http("basic", "basic"),
                http("digest", "digest"),
                http("nullHttp", null),
                apiKey("headerKey", "header", "X-Key"),
                apiKey("queryKey", "query", "api_key"),
                apiKey("cookie", "cookie", "session"),
                apiKey("nullParam", "header", null),
                apiKey("weird", "path", "k"),
                apiKey("nullIn", null, "k")));

    assertThat(credentials)
        .extracting(CSharpClientView.Credential::scheme)
        .containsExactly(
            "basic", "bearer", "cookie", "headerKey", "mixedBearer", "oauth", "oidc", "queryKey");
  }

  @Test
  void bearerLikeSchemesSendTheBearerToken() {
    var credentials =
        CSharpClientView.credentials(
            schemes(
                http("bearer", "bearer"),
                http("mixedBearer", "Bearer"),
                new SecurityScheme("oauth", Kind.OAUTH2, null, null, null),
                new SecurityScheme("oidc", Kind.OPENID_CONNECT, null, null, null)));

    for (String scheme : List.of("bearer", "mixedBearer", "oauth", "oidc")) {
      CSharpClientView.Credential c = credential(credentials, scheme);
      assertThat(c.setting()).isEqualTo("`BearerToken`");
      assertThat(c.condition()).isEqualTo("_options.BearerToken is not null");
      assertThat(c.apply())
          .isEqualTo("SetHeader(request, \"Authorization\", \"Bearer \" + _options.BearerToken!);");
    }
  }

  @Test
  void basicSendsTheBase64TokenOnlyWhenBothPartsAreSet() {
    var c = credential(CSharpClientView.credentials(schemes(http("basic", "basic"))), "basic");
    assertThat(c.setting()).isEqualTo("`BasicUsername` and `BasicPassword`");
    assertThat(c.condition())
        .isEqualTo("_options.BasicUsername is not null && _options.BasicPassword is not null");
    assertThat(c.apply())
        .isEqualTo(
            "SetHeader(request, \"Authorization\", \"Basic \" + BasicToken("
                + "_options.BasicUsername!, _options.BasicPassword!));");
  }

  @Test
  void apiKeyCredentialsFollowTheirLocation() {
    var credentials =
        CSharpClientView.credentials(
            schemes(
                apiKey("headerKey", "header", "X-Key"),
                apiKey("queryKey", "query", "api_key"),
                apiKey("cookie", "cookie", "session")));

    CSharpClientView.Credential header = credential(credentials, "headerKey");
    assertThat(header.setting()).isEqualTo("`ApiKeys[\"headerKey\"]`");
    assertThat(header.condition()).isEqualTo("_options.ApiKeys.ContainsKey(\"headerKey\")");
    assertThat(header.apply())
        .isEqualTo("SetHeader(request, \"X-Key\", _options.ApiKeys[\"headerKey\"]);");

    assertThat(credential(credentials, "queryKey").apply())
        .isEqualTo("SetQuery(query, \"api_key\", _options.ApiKeys[\"queryKey\"]);");

    CSharpClientView.Credential cookie = credential(credentials, "cookie");
    assertThat(cookie.schemeLiteral()).isEqualTo("\"cookie\"");
    assertThat(cookie.condition()).isEqualTo("_options.ApiKeys.ContainsKey(\"cookie\")");
    assertThat(cookie.apply())
        .isEqualTo("AppendCookie(request, \"session\", _options.ApiKeys[\"cookie\"]);");
  }

  @Test
  void schemeNamesReachTheReadmeOnOneLineAndTheCodeEscaped() {
    var c =
        credential(CSharpClientView.credentials(schemes(apiKey("a\u2028b", "header", "X"))), "a b");
    assertThat(c.scheme()).isEqualTo("a b");
    assertThat(c.schemeLiteral()).isEqualTo("\"a\\u2028b\"");
    assertThat(c.setting()).isEqualTo("`ApiKeys[\"a b\"]`");
  }

  @Test
  void defaultBaseUrlIsTheFirstServerWhenItIsAPlainAbsoluteUrl() {
    assertThat(
            CSharpClientView.defaultBaseUrl(
                List.of(new Server("https://api.example.com/v1", null))))
        .isEqualTo("https://api.example.com/v1");
    assertThat(CSharpClientView.defaultBaseUrl(List.of(new Server("https://{host}/v1", null))))
        .isEmpty();
    assertThat(CSharpClientView.defaultBaseUrl(List.of(new Server("/relative", null)))).isEmpty();
    assertThat(
            CSharpClientView.defaultBaseUrl(
                List.of(new Server("https://api.example.com/v1\u2028// injected", null))))
        .isEmpty();
  }
}
