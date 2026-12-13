package dev.emitkit.gen.gosdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GoSecurityTest {

  private static final String CLIENT = "PetstoreClient";

  private static SecurityScheme apiKey(String name, String in, String param) {
    return new SecurityScheme(name, Kind.API_KEY, in, param, null);
  }

  private static SecurityScheme http(String name, String scheme) {
    return new SecurityScheme(name, Kind.HTTP, null, null, scheme);
  }

  private static String textOf(Map<String, SecurityScheme> schemes) {
    return GoSecurity.options(schemes, CLIENT).get(0).text();
  }

  @Test
  void cookieApiKeyAddsACookie() {
    String text = textOf(Map.of("sessionKey", apiKey("sessionKey", "cookie", "session")));
    assertThat(text)
        .contains(
            "func WithSessionKey(value string) Option {",
            "c.credentials[\"sessionKey\"] = func(req *http.Request) {",
            "req.AddCookie(&http.Cookie{Name: \"session\", Value: value})");
  }

  @Test
  void queryApiKeySetsTheParameterSoTheCredentialOverridesAUserValue() {
    String text = textOf(Map.of("queryKey", apiKey("queryKey", "query", "api_key")));
    assertThat(text).contains("query.Set(\"api_key\", value)").doesNotContain("query.Add(");
  }

  @Test
  void unsendableSchemesGetNoOption() {
    Map<String, SecurityScheme> schemes =
        Map.of(
            "digest", http("digest", "digest"),
            "unknownIn", apiKey("unknownIn", "path", "k"),
            "noName", apiKey("noName", "header", null));
    assertThat(GoSecurity.options(schemes, CLIENT)).isEmpty();
  }

  @Test
  void collidingOptionNamesGetAuthSuffixesInSchemeOrder() {
    Map<String, SecurityScheme> schemes =
        Map.of(
            "api_key", apiKey("api_key", "header", "X-Key"),
            "apiKey", apiKey("apiKey", "header", "X-Key"),
            "api-key", apiKey("api-key", "header", "X-Key"));
    assertThat(GoSecurity.options(schemes, CLIENT))
        .extracting(GoSecurity.SecurityOption::option)
        .containsExactly("WithApiKey", "WithApiKeyAuth", "WithApiKeyAuth2");
  }

  @Test
  void schemeNamedBaseURLClashesCaseInsensitivelyWithTheFixedOption() {
    assertThat(GoSecurity.options(Map.of("baseURL", http("baseURL", "bearer")), CLIENT))
        .extracting(GoSecurity.SecurityOption::option)
        .containsExactly("WithBaseUrlAuth");
  }

  @Test
  void schemeNamedHeaderClashesWithTheFixedOption() {
    assertThat(GoSecurity.options(Map.of("header", http("header", "bearer")), CLIENT))
        .extracting(GoSecurity.SecurityOption::option)
        .containsExactly("WithHeaderAuth");
  }

  @Test
  void schemeNameInTheDocCommentIsOneLine() {
    String text = textOf(Map.of("api\nkey", apiKey("api\nkey", "header", "X-Key")));
    assertThat(text.split("\n", -1)[0])
        .isEqualTo("// WithApiKey sends value in the X-Key header for the api key scheme.");
  }
}
