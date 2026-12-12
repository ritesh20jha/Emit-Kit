package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.lang.Nullable;

/**
 * An org-scoped API token. Maps to {@code api_tokens}. Only the SHA-256 hash of the token is
 * stored, never the plaintext. {@code prefix} is the 8-character lookup key that is part of the
 * token, and it is not unique. A token is revoked once and stays revoked.
 */
@Entity
@Table(name = "api_tokens")
public class ApiToken extends BaseEntity {

  @Column(name = "org_id", nullable = false, updatable = false, length = 26)
  private String orgId;

  @Column(name = "name", nullable = false, length = 80)
  private String name;

  @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
  private String tokenHash;

  @Column(name = "prefix", nullable = false, updatable = false, length = 8)
  private String prefix;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "scopes", nullable = false, updatable = false)
  private List<String> scopes;

  @Column(name = "created_by", nullable = false, updatable = false, length = 26)
  private String createdBy;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "last_used_at")
  private Instant lastUsedAt;

  @Column(name = "expires_at")
  private Instant expiresAt;

  @Column(name = "revoked_at")
  private Instant revokedAt;

  protected ApiToken() {}

  /**
   * Creates a token row. The caller generates the token and passes its hash and prefix.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param orgId the organization the token acts for
   * @param name the human label, 1 to 80 characters
   * @param tokenHash the lowercase hex SHA-256 of the full plaintext token
   * @param prefix the 8-character lookup key embedded in the token
   * @param scopes the wire names of the granted scopes, at least one
   * @param createdBy the id of the user who created the token
   * @param createdAt when the token was created
   * @param expiresAt when the token stops working, or {@code null} for no expiry
   */
  public ApiToken(
      @Nullable String id,
      String orgId,
      String name,
      String tokenHash,
      String prefix,
      List<String> scopes,
      String createdBy,
      Instant createdAt,
      @Nullable Instant expiresAt) {
    super(id);
    this.orgId = orgId;
    this.name = name;
    this.tokenHash = tokenHash;
    this.prefix = prefix;
    this.scopes = List.copyOf(scopes);
    this.createdBy = createdBy;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
  }

  /** Marks the token revoked at {@code now}. A token that is already revoked keeps its time. */
  public void revoke(Instant now) {
    if (revokedAt == null) {
      revokedAt = now;
    }
  }

  public String getOrgId() {
    return orgId;
  }

  public String getName() {
    return name;
  }

  public String getTokenHash() {
    return tokenHash;
  }

  public String getPrefix() {
    return prefix;
  }

  public List<String> getScopes() {
    return scopes;
  }

  public String getCreatedBy() {
    return createdBy;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  @Nullable
  public Instant getLastUsedAt() {
    return lastUsedAt;
  }

  @Nullable
  public Instant getExpiresAt() {
    return expiresAt;
  }

  @Nullable
  public Instant getRevokedAt() {
    return revokedAt;
  }
}
