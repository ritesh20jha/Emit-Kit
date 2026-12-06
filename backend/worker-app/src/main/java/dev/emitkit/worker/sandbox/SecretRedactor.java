package dev.emitkit.worker.sandbox;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Masks secret values in publish sandbox output before it leaves the runner. */
public final class SecretRedactor {

  private static final String MASK = "****";
  private static final int MIN_LINE_LENGTH = 8;

  private SecretRedactor() {}

  /**
   * Replaces each secret, and each form of it that output may carry, with {@code ****}, longest
   * first. A multi-line secret also has its long lines masked on their own, and every secret has
   * its Base64 form (UTF-8, trailing padding stripped) masked. Null or blank secrets are ignored.
   *
   * @param output the captured output; null returns null
   * @param secrets exact secret values; null or empty returns {@code output} unchanged
   * @return the output with every candidate form masked
   */
  public static String redact(String output, List<String> secrets) {
    if (output == null || secrets == null || secrets.isEmpty()) {
      return output;
    }
    Set<String> candidates = new HashSet<>();
    for (String secret : secrets) {
      if (secret == null || secret.isBlank()) {
        continue;
      }
      candidates.add(secret);
      if (secret.indexOf('\n') >= 0) {
        for (String line : secret.split("\r?\n")) {
          String trimmed = line.strip();
          if (trimmed.length() >= MIN_LINE_LENGTH) {
            candidates.add(trimmed);
          }
        }
      }
      candidates.add(
          Base64.getEncoder().encodeToString(secret.getBytes(UTF_8)).replaceAll("=+$", ""));
    }
    String result = output;
    for (String candidate :
        candidates.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList()) {
      result = result.replace(candidate, MASK);
    }
    return result;
  }
}
