package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * A repository that EmitKit generates SDKs for. Maps to {@code projects}. The same repository can
 * exist in several organizations, but only once per organization among the projects not deleted. A
 * deleted project is hidden from every query made through this entity; its runs are kept.
 */
@Entity
@Table(name = "projects")
@SQLRestriction("deleted_at IS NULL")
public class Project extends BaseEntity {

  @Column(name = "org_id", nullable = false, length = 26)
  private String orgId;

  @Column(name = "repo_full_name", nullable = false, length = 255)
  private String repoFullName;

  @Column(name = "spec_path", nullable = false, length = 255)
  private String specPath;

  @Column(name = "default_branch", nullable = false, length = 255)
  private String defaultBranch;

  @Enumerated(EnumType.STRING)
  @Column(name = "output_mode", nullable = false, length = 16)
  private OutputMode outputMode;

  @Column(name = "output_repo_full_name", length = 255)
  private String outputRepoFullName;

  @Enumerated(EnumType.STRING)
  @Column(name = "pr_previews", nullable = false, length = 3)
  private PrPreviews prPreviews = PrPreviews.OFF;

  @Column(name = "webhook_id")
  private Long webhookId;

  @Column(name = "webhook_secret_enc")
  private String webhookSecretEnc;

  @Column(name = "created_by", nullable = false, length = 26)
  private String createdBy;

  @Column(name = "deleted_at")
  private Instant deletedAt;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected Project() {}

  /**
   * Creates a project.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param createdBy the id of the user who connected the repository
   */
  public Project(
      String id,
      String orgId,
      String repoFullName,
      String specPath,
      String defaultBranch,
      OutputMode outputMode,
      String createdBy) {
    super(id);
    this.orgId = orgId;
    this.repoFullName = repoFullName;
    this.specPath = specPath;
    this.defaultBranch = defaultBranch;
    this.outputMode = outputMode;
    this.createdBy = createdBy;
  }

  public String getOrgId() {
    return orgId;
  }

  public String getRepoFullName() {
    return repoFullName;
  }

  public String getSpecPath() {
    return specPath;
  }

  public String getDefaultBranch() {
    return defaultBranch;
  }

  public OutputMode getOutputMode() {
    return outputMode;
  }

  public String getOutputRepoFullName() {
    return outputRepoFullName;
  }

  public void setOutputRepoFullName(String outputRepoFullName) {
    this.outputRepoFullName = outputRepoFullName;
  }

  public PrPreviews getPrPreviews() {
    return prPreviews;
  }

  public void setPrPreviews(PrPreviews prPreviews) {
    this.prPreviews = prPreviews;
  }

  public Long getWebhookId() {
    return webhookId;
  }

  public void setWebhookId(Long webhookId) {
    this.webhookId = webhookId;
  }

  public String getWebhookSecretEnc() {
    return webhookSecretEnc;
  }

  public void setWebhookSecretEnc(String webhookSecretEnc) {
    this.webhookSecretEnc = webhookSecretEnc;
  }

  public String getCreatedBy() {
    return createdBy;
  }

  /** Marks the project deleted as of {@code at}. The row stays, so its runs keep their project. */
  public void markDeleted(Instant at) {
    this.deletedAt = at;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
