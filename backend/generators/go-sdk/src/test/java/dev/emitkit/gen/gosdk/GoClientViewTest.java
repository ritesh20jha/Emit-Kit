package dev.emitkit.gen.gosdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.spec.model.Server;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GoClientViewTest {

  private static final NameStrategy GO = NameStrategy.forLanguage(Language.GO);

  @ParameterizedTest
  @CsvSource({
    "github.com/acme/pets-sdk, petssdk",
    "github.com/acme/pets-sdk/v2, petssdk",
    "gopkg.in/yaml.v3, yaml",
    "example.com/main, mainsdk",
    "example.com/type, typesdk",
    "example.com/string, stringsdk",
    "example.com/append, appendsdk",
    "example.com/2fa, sdk2fa",
    "example.com/---, sdk",
    "v2, v2"
  })
  void packageNameFollowsTheModulePathRules(String modulePath, String expected) {
    assertThat(GoClientView.packageName(modulePath, GO)).isEqualTo(expected);
  }

  @Test
  void oneLineReplacesControlCharactersAndByteOrderMarks() {
    assertThat(GoClientView.oneLine("Pet\u0000store﻿  API\n v1")).isEqualTo("Pet store API v1");
  }

  @Test
  void goStringEscapesQuotesBackslashesAndControlCharacters() {
    assertThat(GoClientView.goString("a\"b\\c\n\t\u0001"))
        .isEqualTo("\"a\\\"b\\\\c\\n\\t\\u0001\"");
  }

  @Test
  void goStringEscapesByteOrderMarksThatGoRejectsInsideAFile() {
    assertThat(GoClientView.goString("a\uFEFFb")).isEqualTo("\"a\\ufeffb\"");
  }

  @Test
  void clientSuffixIsAddedOnlyWhenMissing() {
    assertThat(GoClientView.clientName("Petstore")).isEqualTo("PetstoreClient");
    assertThat(GoClientView.clientName("PetstoreClient")).isEqualTo("PetstoreClient");
  }

  @Test
  void defaultBaseUrlDropsOneTrailingSlash() {
    assertThat(
            GoClientView.defaultBaseUrl(List.of(new Server("https://api.example.com/v1/", null))))
        .isEqualTo("https://api.example.com/v1");
  }

  @Test
  void templatedOrRelativeFirstServerHasNoDefaultBaseUrl() {
    assertThat(GoClientView.defaultBaseUrl(List.of(new Server("https://{host}/v1", null))))
        .isEmpty();
    assertThat(GoClientView.defaultBaseUrl(List.of(new Server("/v1", null)))).isEmpty();
  }
}
