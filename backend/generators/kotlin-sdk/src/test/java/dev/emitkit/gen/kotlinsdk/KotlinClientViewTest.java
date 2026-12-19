package dev.emitkit.gen.kotlinsdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KotlinClientViewTest {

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

  private static KotlinClientView.Credential credential(
      List<KotlinClientView.Credential> credentials, String scheme) {
    return credentials.stream().filter(c -> c.scheme().equals(scheme)).findFirst().orElseThrow();
  }

  @Test
  void cookieApiKeyIsSentAsACookie() {
    var c =
        credential(
            KotlinClientView.credentials(schemes(apiKey("session", "cookie", "sid"))), "session");

    assertThat(c.schemeLiteral()).isEqualTo("\"session\"");
    assertThat(c.setting()).isEqualTo("`apiKeys[\"session\"]`");
    assertThat(c.condition()).isEqualTo("config.apiKeys.containsKey(\"session\")");
    assertThat(c.apply())
        .isEqualTo("appendCookie(request, \"sid\", config.apiKeys.getValue(\"session\"))");
  }

  @Test
  void apiKeysInHeaderAndQueryAreSentWhereTheyBelong() {
    var credentials =
        KotlinClientView.credentials(
            schemes(apiKey("headerKey", "header", "X-Key"), apiKey("queryKey", "query", "k")));

    assertThat(credential(credentials, "headerKey").apply())
        .isEqualTo("request.headers.set(\"X-Key\", config.apiKeys.getValue(\"headerKey\"))");
    assertThat(credential(credentials, "queryKey").apply())
        .isEqualTo("request.url.parameters.set(\"k\", config.apiKeys.getValue(\"queryKey\"))");
  }

  @Test
  void bearerOAuth2AndOpenIdConnectSendTheBearerToken() {
    var credentials =
        KotlinClientView.credentials(
            schemes(
                http("bearer", "bearer"),
                http("mixedBearer", "Bearer"),
                new SecurityScheme("oauth", Kind.OAUTH2, null, null, null),
                new SecurityScheme("oidc", Kind.OPENID_CONNECT, null, null, null)));

    assertThat(credentials)
        .extracting(KotlinClientView.Credential::scheme)
        .containsExactly("bearer", "mixedBearer", "oauth", "oidc");
    for (var c : credentials) {
      assertThat(c.setting()).isEqualTo("`bearerToken`");
      assertThat(c.condition()).isEqualTo("config.bearerToken != null");
      assertThat(c.apply())
          .isEqualTo(
              "request.headers.set(HttpHeaders.Authorization, \"Bearer \" + config.bearerToken!!)");
    }
  }

  @Test
  void basicSendsTheBase64TokenOnlyWhenBothPartsAreSet() {
    var c = credential(KotlinClientView.credentials(schemes(http("basic", "basic"))), "basic");

    assertThat(c.setting()).isEqualTo("`basicUsername` and `basicPassword`");
    assertThat(c.condition())
        .isEqualTo("config.basicUsername != null && config.basicPassword != null");
    assertThat(c.apply())
        .isEqualTo(
            "request.headers.set(HttpHeaders.Authorization, \"Basic \" + basicToken("
                + "config.basicUsername!!, config.basicPassword!!))");
  }

  @Test
  void schemesTheSdkCannotSendProduceNoCredential() {
    List<SecurityScheme> unsendable =
        List.of(
            http("digest", "digest"),
            http("nullHttp", null),
            apiKey("path", "path", "k"),
            apiKey("nullIn", null, "k"),
            apiKey("blankName", "header", " "),
            apiKey("nullName", "header", null));

    for (SecurityScheme scheme : unsendable) {
      assertThat(KotlinClientView.credentials(schemes(scheme))).as(scheme.name()).isEmpty();
    }
  }
}
