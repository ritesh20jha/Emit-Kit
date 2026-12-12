package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A registry credential of an org. The secret bundle is stored encrypted in {@code secretEnc}; the
 * JSON {@code metadata} holds the non-secret settings. Maps to {@code publish_credentials}.
 */
@Entity
@Table(name = "publish_credentials")
public class PublishCredential extends BaseEntity {

  @Column(name = "org_id", nullable = false, length = 26)
  private String orgId;

  @Enumerated(EnumType.STRING)
  @Column(name = "registry", nullable = false, length = 20)
  private PublishRegistry registry;

  @Column(name = "name", nullable = false, length = 100)
  private String name;

  @Column(name = "secret_enc", nullable = false)
  private String secretEnc;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "metadata", nullable = false)
  private String metadata;

  @Column(name = "created_by", nullable = false, length = 26)
  private String createdBy;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "rotated_at")
  private Instant rotatedAt;

  protected PublishCredential() {}

  /**
   * Creates a credential. The id is known before the first write, so the secret can be encrypted
   * against it.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param metadata the JSON object of non-secret settings
   * @param secretEnc the encrypted secret bundle
   */
  public PublishCredential(
      String id,
      String orgId,
      PublishRegistry registry,
      String name,
      String secretEnc,
      String metadata,
      String createdBy) {
    super(id);
    this.orgId = orgId;
    this.registry = registry;
    this.name = name;
    this.secretEnc = secretEnc;
    this.metadata = metadata;
    this.createdBy = createdBy;
    this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
  }

  public String getOrgId() {
    return orgId;
  }

  public PublishRegistry getRegistry() {
    return registry;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getSecretEnc() {
    return secretEnc;
  }

  public void setSecretEnc(String secretEnc) {
    this.secretEnc = secretEnc;
  }

  public String getMetadata() {
    return metadata;
  }

  public void setMetadata(String metadata) {
    this.metadata = metadata;
  }

  public String getCreatedBy() {
    return createdBy;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getRotatedAt() {
    return rotatedAt;
  }

  public void setRotatedAt(Instant rotatedAt) {
    this.rotatedAt = rotatedAt;
  }
}
