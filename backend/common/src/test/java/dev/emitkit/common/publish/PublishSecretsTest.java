package dev.emitkit.common.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PublishSecretsTest {

  private static final String TOKEN = "tok-SECRET-1";
  private static final String GPG_KEY = "KEY-SECRET-2";
  private static final String PASSPHRASE = "PASS-SECRET-3";

  @Test
  void publishSecrets_roundTripsJson_rejectsUnknownFields() {
    PublishSecrets secrets = new PublishSecrets(TOKEN, GPG_KEY, PASSPHRASE);

    PublishSecrets parsed = PublishSecrets.fromJson(secrets.toJson());

    assertThat(parsed).isEqualTo(secrets);
    assertThatThrownBy(
            () -> PublishSecrets.fromJson("{\"token\":\"" + TOKEN + "\",\"unexpected\":\"x\"}"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void publishSecrets_unknownFieldErrorDoesNotEchoSecrets() {
    String json =
        "{\"token\":\""
            + TOKEN
            + "\",\"gpgPrivateKey\":\""
            + GPG_KEY
            + "\",\"gpgPassphrase\":\""
            + PASSPHRASE
            + "\",\"unexpected\":\"x\"}";

    assertThatThrownBy(() -> PublishSecrets.fromJson(json))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining(TOKEN)
        .hasMessageNotContaining(GPG_KEY)
        .hasMessageNotContaining(PASSPHRASE);
  }

  @Test
  void publishSecrets_toJsonOmitsNullFields() {
    assertThat(new PublishSecrets(TOKEN, null, null).toJson())
        .isEqualTo("{\"token\":\"" + TOKEN + "\"}");
  }

  @Test
  void publishSecrets_toStringIsRedacted() {
    PublishSecrets secrets = new PublishSecrets(TOKEN, GPG_KEY, PASSPHRASE);

    assertThat(secrets.toString()).isEqualTo("PublishSecrets[redacted]");
    assertThat(secrets.toString()).doesNotContain(TOKEN, GPG_KEY, PASSPHRASE);
  }
}
