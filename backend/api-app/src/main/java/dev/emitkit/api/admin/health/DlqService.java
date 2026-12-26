package dev.emitkit.api.admin.health;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Reads and acts on the messages of the dead-letter queues. */
final class DlqService {

  /** Hex characters kept from the payload digest: 128 bits, enough to tell messages apart. */
  private static final int DIGEST_HEX_LENGTH = 32;

  private DlqService() {}

  /**
   * The id an operator sees for a message: its AMQP {@code message_id} when set, otherwise the
   * start of the SHA-256 of the payload. The same message gets the same id on every peek.
   */
  static String messageId(String amqpMessageId, byte[] payload) {
    if (amqpMessageId != null && !amqpMessageId.isBlank()) {
      return amqpMessageId;
    }
    return HexFormat.of().formatHex(sha256(payload)).substring(0, DIGEST_HEX_LENGTH);
  }

  private static byte[] sha256(byte[] payload) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(payload);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every JVM provides SHA-256", e);
    }
  }
}
