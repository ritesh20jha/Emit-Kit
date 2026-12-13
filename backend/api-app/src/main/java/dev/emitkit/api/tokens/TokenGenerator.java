package dev.emitkit.api.tokens;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Issues API tokens in the form {@code ek_<prefix>_<secret>}, where the prefix is 8 characters and
 * the secret is 32 characters, both drawn from {@code 0-9A-Za-z} with {@link SecureRandom}. Only
 * the SHA-256 hash is stored; the plaintext is shown to the caller once.
 */
public final class TokenGenerator {

  private static final String TOKEN_PREFIX = "ek_";
  private static final String ALPHABET =
      "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
  private static final int PREFIX_LENGTH = 8;
  private static final int SECRET_LENGTH = 32;

  private static final SecureRandom RANDOM = new SecureRandom();

  private TokenGenerator() {}

  /**
   * Generates a new token.
   *
   * @return the plaintext, its prefix, and the SHA-256 hash of the plaintext
   */
  public static GeneratedToken generate() {
    String prefix = randomChars(PREFIX_LENGTH);
    String secret = randomChars(SECRET_LENGTH);
    String plaintext = TOKEN_PREFIX + prefix + "_" + secret;
    return new GeneratedToken(plaintext, prefix, hash(plaintext));
  }

  /**
   * Hashes a plaintext token for storage.
   *
   * @param plaintext the full token, such as {@code ek_...}
   * @return the lowercase hex SHA-256 digest, 64 characters
   */
  public static String hash(String plaintext) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(plaintext.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available on this JVM", e);
    }
  }

  private static String randomChars(int length) {
    // SecureRandom.nextInt(bound) rejects out-of-range draws internally, so it has no modulo bias.
    StringBuilder sb = new StringBuilder(length);
    for (int i = 0; i < length; i++) {
      sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
    }
    return sb.toString();
  }

  /**
   * A freshly generated token. {@code plaintext} is the only copy of the secret, so {@link
   * #toString()} leaves it out.
   *
   * @param plaintext the full token, shown to the caller once
   * @param prefix the 8-character lookup prefix embedded in the token
   * @param hash the lowercase hex SHA-256 of {@code plaintext}, the value to store
   */
  public record GeneratedToken(String plaintext, String prefix, String hash) {

    @Override
    public String toString() {
      return "GeneratedToken[prefix=" + prefix + ", plaintext=<redacted>, hash=<redacted>]";
    }
  }
}
