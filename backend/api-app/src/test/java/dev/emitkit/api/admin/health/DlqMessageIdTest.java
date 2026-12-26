package dev.emitkit.api.admin.health;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DlqMessageIdTest {

  /** The first 32 hex characters of SHA-256("hello"). */
  private static final String HELLO_HASH = "2cf24dba5fb0a30e26e83b2ac5b9e29e";

  @Test
  void messageIdUsesAmqpMessageIdWhenPresent() {
    assertThat(DlqService.messageId("m-1", "{}".getBytes())).isEqualTo("m-1");
  }

  @Test
  void messageIdFallsBackToSha256OfPayload() {
    assertThat(DlqService.messageId(null, "hello".getBytes())).isEqualTo(HELLO_HASH);
  }

  @Test
  void blankMessageIdFallsBackToSha256OfPayload() {
    assertThat(DlqService.messageId("", "hello".getBytes())).isEqualTo(HELLO_HASH);
  }
}
