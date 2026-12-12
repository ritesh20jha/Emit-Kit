package dev.emitkit.common.publish;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The plaintext secret of a publish credential, stored encrypted in {@code publish_credentials}.
 * Which fields are required depends on the registry; that check belongs to the caller. Unset fields
 * are {@code null} and are left out of the JSON.
 *
 * <p>{@link #toString()} is redacted so that a stray log line cannot leak a secret.
 *
 * @param token the registry API token; set for NPM, PYPI and MAVEN_CENTRAL
 * @param gpgPrivateKey the armored GPG private key; set for MAVEN_CENTRAL only
 * @param gpgPassphrase the passphrase of {@code gpgPrivateKey}; set for MAVEN_CENTRAL only
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PublishSecrets(String token, String gpgPrivateKey, String gpgPassphrase) {

  private static final String MALFORMED = "secret must be a JSON object with known fields only";

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  /**
   * Serializes this bundle to the JSON that is encrypted into the credential's secret column.
   *
   * @return the bundle as one JSON object, without null fields
   */
  public String toJson() {
    return JSON.writeValueAsString(this);
  }

  /**
   * Parses a bundle produced by {@link #toJson}. Unknown fields are rejected.
   *
   * <p>The cause is not chained: Jackson's messages echo the input, which holds the secrets.
   *
   * @param json the bundle as one JSON object
   * @return the bundle
   * @throws IllegalArgumentException if the JSON is malformed, is not an object, or has a field
   *     other than {@code token}, {@code gpgPrivateKey} or {@code gpgPassphrase}
   */
  public static PublishSecrets fromJson(String json) {
    PublishSecrets secrets;
    try {
      secrets = JSON.readValue(json, PublishSecrets.class);
    } catch (JacksonException e) {
      throw new IllegalArgumentException(MALFORMED);
    }
    if (secrets == null) {
      throw new IllegalArgumentException(MALFORMED);
    }
    return secrets;
  }

  /** Returns {@code PublishSecrets[redacted]}; the values are never printed. */
  @Override
  public String toString() {
    return "PublishSecrets[redacted]";
  }
}
