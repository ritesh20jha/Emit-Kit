package dev.emitkit.worker.sandbox;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class SecretRedactorTest {

  @Test
  void masksEachSecretValue_longestFirst() {
    String output = "x abcdef y";

    assertThat(SecretRedactor.redact(output, List.of("abc", "abcdef"))).isEqualTo("x **** y");
  }

  @Test
  void masksEveryLongLineOfAMultilineKey() {
    List<String> lines =
        List.of(
            "-----BEGIN KEY-----",
            "MIIEpAIBAAKCAQEA7vN2kQd3",
            "fXm9LpReZq8Hw1Ys0TnBcDfG",
            "=Xy9Q",
            "-----END KEY-----");
    String key = String.join("\n", lines);
    // The full multi-line value is absent; each line appears on its own.
    String output = "key: " + String.join(" | ", lines);

    assertThat(SecretRedactor.redact(output, List.of(key)))
        .isEqualTo("key: **** | **** | **** | =Xy9Q | ****");
  }

  @Test
  void masksBase64FormOfValue() {
    String token = "npm_s3cr3tT0kenValue";
    String b64 = Base64.getEncoder().encodeToString(token.getBytes(UTF_8)).replaceAll("=+$", "");
    String output = "//registry.npmjs.org/:_auth=" + b64 + "\n";

    assertThat(SecretRedactor.redact(output, List.of(token)))
        .isEqualTo("//registry.npmjs.org/:_auth=****\n");
  }

  @Test
  void blankAndNullSecretsIgnored() {
    List<String> secrets = Arrays.asList("", null, "   ");

    assertThat(SecretRedactor.redact("hello", secrets)).isEqualTo("hello");
  }

  @Test
  void outputWithoutSecrets_unchanged() {
    assertThat(SecretRedactor.redact("hello world", List.of("tok-123456")))
        .isEqualTo("hello world");
    assertThat(SecretRedactor.redact("hello world", List.of())).isEqualTo("hello world");
    assertThat(SecretRedactor.redact(null, List.of("tok-123456"))).isNull();
  }
}
