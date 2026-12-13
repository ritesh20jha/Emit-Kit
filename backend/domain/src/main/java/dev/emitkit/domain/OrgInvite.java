package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import org.springframework.lang.Nullable;

/**
 * An invitation to join an organization, sent by email. Maps to {@code org_invites}. Only the hash
 * of the raw token is used for lookup; {@code tokenEnc} holds the encrypted token until the invite
 * is accepted, when it is cleared.
 */
@Entity
@Table(name = "org_invites")
public class OrgInvite extends BaseEntity {

  @Column(name = "org_id", nullable = false, updatable = false, length = 26)
  private String orgId;

  @Column(name = "email", nullable = false, updatable = false, length = 255)
  private String email;

  @Enumerated(EnumType.STRING)
  @Column(name = "role", nullable = false, length = 16)
  private Role role;

  @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
  private String tokenHash;

  @Nullable
  @Column(name = "token_enc")
  private String tokenEnc;

  @Column(name = "invited_by", nullable = false, updatable = false, length = 26)
  private String invitedBy;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

  @Nullable
  @Column(name = "accepted_at")
  private Instant acceptedAt;

  @Nullable
  @Column(name = "accepted_by", length = 26)
  private String acceptedBy;

  protected OrgInvite() {}

  /**
   * Creates a pending invite.
   *
   * @param id the ULID to use; the caller passes it in so the encryption context can bind to it
   * @param tokenEnc the encrypted raw token, or {@code null}
   */
  public OrgInvite(
      String id,
      String orgId,
      String email,
      Role role,
      String tokenHash,
      @Nullable String tokenEnc,
      String invitedBy,
      Instant createdAt,
      Instant expiresAt) {
    super(id);
    this.orgId = orgId;
    this.email = email;
    this.role = role;
    this.tokenHash = tokenHash;
    this.tokenEnc = tokenEnc;
    this.invitedBy = invitedBy;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
  }

  /** Marks the invite accepted by {@code userId} and clears the encrypted token. */
  public void accept(String userId, Instant now) {
    this.acceptedAt = now;
    this.acceptedBy = userId;
    this.tokenEnc = null;
  }

  /** Moves the expiry to {@code expiresAt}. */
  public void renew(Instant expiresAt) {
    this.expiresAt = expiresAt;
  }

  /** True from {@code expiresAt} onwards. */
  public boolean isExpired(Instant now) {
    return !now.isBefore(expiresAt);
  }

  public boolean isAccepted() {
    return acceptedAt != null;
  }

  public String getOrgId() {
    return orgId;
  }

  public String getEmail() {
    return email;
  }

  public Role getRole() {
    return role;
  }

  public String getTokenHash() {
    return tokenHash;
  }

  @Nullable
  public String getTokenEnc() {
    return tokenEnc;
  }

  public String getInvitedBy() {
    return invitedBy;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  @Nullable
  public Instant getAcceptedAt() {
    return acceptedAt;
  }

  @Nullable
  public String getAcceptedBy() {
    return acceptedBy;
  }
}
