package dev.emitkit.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.api.jobs.EncryptedColumns.EncryptedColumn;
import org.junit.jupiter.api.Test;

class EncryptedColumnsTest {

  @Test
  void publishCredentialsSecretEnc_isRegisteredForRewrap() {
    assertThat(EncryptedColumns.ALL)
        .contains(new EncryptedColumn("publish_credentials", "secret_enc", "id"));
  }

  @Test
  void notificationChannelTarget_isRegisteredForRewrap() {
    assertThat(EncryptedColumns.ALL)
        .contains(new EncryptedColumn("notification_channels", "target_enc", "id"));
  }
}
