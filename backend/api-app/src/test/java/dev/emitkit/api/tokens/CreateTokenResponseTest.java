package dev.emitkit.api.tokens;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CreateTokenResponseTest {

  private static final String PLAINTEXT = "ek_abcd1234_" + "Z".repeat(32);

  @Test
  void toString_omitsPlaintextToken() {
    CreateTokenResponse response = response();

    assertThat(response.toString())
        .doesNotContain(PLAINTEXT)
        .doesNotContain("Z".repeat(32))
        .contains("<redacted>");
  }

  @Test
  void toString_keepsPrefix() {
    assertThat(response().toString()).contains("prefix=abcd1234");
  }

  private static CreateTokenResponse response() {
    return new CreateTokenResponse(
        PLAINTEXT,
        "01ARZ3NDEKTSV4RRFFQ69G5FAV",
        "ci",
        "abcd1234",
        List.of("runs:trigger"),
        Instant.parse("2026-01-01T00:00:00Z"),
        null);
  }
}
