package dev.emitkit.api.publishing;

import dev.emitkit.api.audit.AuditMetadata;
import dev.emitkit.api.audit.Audited;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.PublishCredential;
import dev.emitkit.domain.PublishCredentialRepository;
import dev.emitkit.domain.PublishRegistry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Registry credentials of an org. The secret bundle is validated for its registry, encrypted
 * against its row, and never returned: responses carry {@code secretSet} only. Every write is
 * audited with the field names that changed, never the values.
 *
 * <p>The controller checks {@code PUBLISH_MANAGE} before any method here runs. Each method that
 * takes a credential id loads it through its org, so a foreign id reads as not found.
 */
@Service
public class PublishCredentialService {

  /** The result of a write: the credential as returned, and the field names that changed. */
  public record CredentialChange(
      PublishCredentialResponse credential, List<String> changedFields) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TABLE = "publish_credentials";
  private static final String COLUMN = "secret_enc";
  private static final String NOT_FOUND_DETAIL = "publish credential not found";
  private static final String NAME_TAKEN = "a publish credential with this name already exists";
  private static final String IN_USE = "publish credential is used by a publish target";
  private static final String TOKEN = "token";
  private static final String GPG_PRIVATE_KEY = "gpgPrivateKey";
  private static final String GPG_PASSPHRASE = "gpgPassphrase";
  private static final String NAMESPACE = "namespace";
  private static final String GPG_KEY_ID = "gpgKeyId";
  private static final int MAX_NAME_LENGTH = 100;

  private final PublishCredentialRepository credentials;
  private final ProjectPublishTargetRepository targets;
  private final SecretCipher cipher;

  public PublishCredentialService(
      PublishCredentialRepository credentials,
      ProjectPublishTargetRepository targets,
      SecretCipher cipher) {
    this.credentials = credentials;
    this.targets = targets;
    this.cipher = cipher;
  }

  /** The org's credentials, by name. */
  public PublishCredentialList list(String orgId) {
    return new PublishCredentialList(
        credentials.findByOrgIdOrderByNameAsc(orgId).stream()
            .map(PublishCredentialService::toResponse)
            .toList());
  }

  /**
   * Creates a credential with its secret encrypted against the new row.
   *
   * @throws AppException VALIDATION_FAILED for a bad name, metadata or secret bundle, naming the
   *     field; CONFLICT when the name is taken in the org
   */
  @Transactional
  @Audited(
      action = "publish.credentials_update",
      targetType = "publish_credential",
      target = "#result.credential().id()",
      org = "#orgId",
      metadata =
          "{'operation': 'create', 'registry': #result.credential().registry().name(),"
              + " 'changedFields': #result.changedFields()}")
  public CredentialChange create(
      String orgId, CreatePublishCredentialRequest request, String userId) {
    if (request.registry() == null) {
      throw invalid("registry is required");
    }
    String name = validName(request.name());
    if (credentials.existsByOrgIdAndName(orgId, name)) {
      throw nameTaken();
    }
    JsonNode metadata = metadataFor(request.registry(), request.metadata());
    String secret = secretFor(request.registry(), request.secret()).toJson();

    // The id is known before the first write, so the secret is bound to the row it will sit in.
    PublishCredential credential =
        new PublishCredential(
            null, orgId, request.registry(), name, "", JSON.writeValueAsString(metadata), userId);
    credential.setSecretEnc(encrypt(secret, credential.getId()));
    PublishCredential saved = saveOrConflict(credential);
    return new CredentialChange(
        toResponse(saved), AuditMetadata.changedFields(Map.of(), snapshot(saved)));
  }

  /**
   * Updates a credential. A present {@code secret} replaces the bundle, validated for the
   * credential's own registry, and sets {@code rotated_at}. A present {@code metadata} replaces the
   * whole object. The registry cannot change.
   *
   * @throws AppException NOT_FOUND for a credential of another org; VALIDATION_FAILED for a {@code
   *     registry} field, or a bad value naming its field; CONFLICT when the new name is taken
   */
  @Transactional
  @Audited(
      action = "publish.credentials_update",
      targetType = "publish_credential",
      target = "#cid",
      org = "#orgId",
      metadata =
          "{'operation': 'update', 'registry': #result.credential().registry().name(),"
              + " 'changedFields': #result.changedFields()}")
  public CredentialChange update(String orgId, String cid, UpdatePublishCredentialRequest request) {
    PublishCredential credential = find(orgId, cid);
    if (request.registry() != null) {
      throw invalid("registry cannot be changed");
    }
    if (request.name() == null && !isPresent(request.metadata()) && !isPresent(request.secret())) {
      // The binder ignores unknown fields, so a misspelt field would otherwise write an empty
      // audit.
      throw invalid("request must change name, metadata or secret");
    }
    Map<String, Object> before = snapshot(credential);

    if (request.name() != null) {
      String name = validName(request.name());
      if (!name.equals(credential.getName()) && credentials.existsByOrgIdAndName(orgId, name)) {
        throw nameTaken();
      }
      credential.setName(name);
    }
    if (isPresent(request.metadata())) {
      credential.setMetadata(
          JSON.writeValueAsString(metadataFor(credential.getRegistry(), request.metadata())));
    }
    if (isPresent(request.secret())) {
      String secret = secretFor(credential.getRegistry(), request.secret()).toJson();
      credential.setSecretEnc(encrypt(secret, credential.getId()));
      credential.setRotatedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
    }
    PublishCredential saved = saveOrConflict(credential);
    return new CredentialChange(
        toResponse(saved), AuditMetadata.changedFields(before, snapshot(saved)));
  }

  /**
   * Deletes a credential that no publish target uses.
   *
   * @throws AppException NOT_FOUND for a credential of another org; CONFLICT when a target uses it
   */
  @Transactional
  @Audited(
      action = "publish.credentials_update",
      targetType = "publish_credential",
      target = "#cid",
      org = "#orgId",
      metadata =
          "{'operation': 'delete', 'registry': #result.credential().registry().name(),"
              + " 'changedFields': #result.changedFields()}")
  public CredentialChange delete(String orgId, String cid) {
    PublishCredential credential = find(orgId, cid);
    PublishCredentialResponse response = toResponse(credential);
    Map<String, Object> before = snapshot(credential);
    if (targets.existsByCredentialId(cid)) {
      throw inUse(null);
    }
    try {
      credentials.delete(credential);
      // The foreign key restricts a delete that races a new target; it surfaces as a conflict.
      credentials.flush();
    } catch (DataIntegrityViolationException e) {
      throw inUse(e);
    }
    return new CredentialChange(response, AuditMetadata.changedFields(before, Map.of()));
  }

  private PublishCredential find(String orgId, String cid) {
    return credentials
        .findByIdAndOrgId(cid, orgId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, NOT_FOUND_DETAIL));
  }

  private PublishCredential saveOrConflict(PublishCredential credential) {
    try {
      return credentials.saveAndFlush(credential);
    } catch (DataIntegrityViolationException e) {
      // The unique (org, name) constraint is the backstop for two requests that both pass the
      // check.
      throw nameTaken(e);
    }
  }

  private String encrypt(String secretJson, String credentialId) {
    return cipher.encrypt(secretJson, new SecretContext(TABLE, COLUMN, credentialId));
  }

  /** The metadata to store: the given object, or {@code {}}. A missing key fails for MAVEN. */
  private static JsonNode metadataFor(PublishRegistry registry, JsonNode given) {
    JsonNode metadata = isPresent(given) ? given : JSON.createObjectNode();
    if (!metadata.isObject()) {
      throw invalid("metadata must be a JSON object");
    }
    if (registry == PublishRegistry.MAVEN_CENTRAL) {
      textField(metadata, NAMESPACE, "metadata.namespace");
      textField(metadata, GPG_KEY_ID, "metadata.gpgKeyId");
    }
    return metadata;
  }

  /**
   * The secret bundle for a registry. NPM and PYPI take a token only. MAVEN_CENTRAL takes a token,
   * a GPG private key and its passphrase. Any other field is refused without echoing its name or
   * value.
   */
  private static PublishSecrets secretFor(PublishRegistry registry, JsonNode secret) {
    if (!isPresent(secret)) {
      throw invalid("secret is required");
    }
    if (!secret.isObject()) {
      throw invalid("secret must be an object");
    }
    boolean maven = registry == PublishRegistry.MAVEN_CENTRAL;
    if (!maven && (hasValue(secret, GPG_PRIVATE_KEY) || hasValue(secret, GPG_PASSPHRASE))) {
      String field = hasValue(secret, GPG_PRIVATE_KEY) ? GPG_PRIVATE_KEY : GPG_PASSPHRASE;
      throw invalid("secret." + field + " is not allowed for " + registry);
    }
    int known = 0;
    for (String field : List.of(TOKEN, GPG_PRIVATE_KEY, GPG_PASSPHRASE)) {
      if (secret.has(field)) {
        known++;
      }
    }
    if (secret.size() != known) {
      throw invalid("secret has a field that is not allowed for " + registry);
    }
    String token = textField(secret, TOKEN, "secret.token");
    if (!maven) {
      return new PublishSecrets(token, null, null);
    }
    String gpgPrivateKey = textField(secret, GPG_PRIVATE_KEY, "secret.gpgPrivateKey");
    String gpgPassphrase = textField(secret, GPG_PASSPHRASE, "secret.gpgPassphrase");
    return new PublishSecrets(token, gpgPrivateKey, gpgPassphrase);
  }

  /** A required, non-blank string field. The message names the field and never the value. */
  private static String textField(JsonNode node, String field, String label) {
    JsonNode value = node.get(field);
    if (!isPresent(value)) {
      throw invalid(label + " is required");
    }
    if (!value.isString()) {
      throw invalid(label + " must be a string");
    }
    if (value.asString().isBlank()) {
      throw invalid(label + " is required");
    }
    return value.asString();
  }

  private static String validName(String name) {
    if (name == null || name.isBlank()) {
      throw invalid("name is required");
    }
    if (name.length() > MAX_NAME_LENGTH) {
      throw invalid("name must be 1 to 100 characters");
    }
    return name;
  }

  /**
   * The fields the audit compares. The secret is its ciphertext, so a new secret always differs.
   */
  private static Map<String, Object> snapshot(PublishCredential credential) {
    return Map.of(
        "name", credential.getName(),
        "registry", credential.getRegistry(),
        "metadata", credential.getMetadata(),
        "secret", credential.getSecretEnc());
  }

  private static PublishCredentialResponse toResponse(PublishCredential credential) {
    return new PublishCredentialResponse(
        credential.getId(),
        credential.getRegistry(),
        credential.getName(),
        JSON.readTree(credential.getMetadata()),
        true,
        credential.getCreatedAt(),
        credential.getRotatedAt());
  }

  private static boolean isPresent(JsonNode node) {
    return node != null && !node.isNull();
  }

  private static boolean hasValue(JsonNode object, String field) {
    return isPresent(object.get(field));
  }

  private static AppException invalid(String detail) {
    return new AppException(ErrorCode.VALIDATION_FAILED, detail);
  }

  private static AppException nameTaken() {
    return new AppException(ErrorCode.CONFLICT, NAME_TAKEN);
  }

  private static AppException nameTaken(Throwable cause) {
    return new AppException(ErrorCode.CONFLICT, NAME_TAKEN, Map.of(), cause);
  }

  private static AppException inUse(Throwable cause) {
    return new AppException(ErrorCode.CONFLICT, IN_USE, Map.of(), cause);
  }
}
