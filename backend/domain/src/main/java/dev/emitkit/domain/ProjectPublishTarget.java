package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * Where one generated SDK of a spec source is published, and with which credential. At most one
 * target per spec source and generator. Maps to {@code project_publish_targets}.
 */
@Entity
@Table(name = "project_publish_targets")
public class ProjectPublishTarget extends BaseEntity {

  @Column(name = "project_id", nullable = false, length = 26)
  private String projectId;

  @Column(name = "spec_source_id", nullable = false, length = 26)
  private String specSourceId;

  @Enumerated(EnumType.STRING)
  @Column(name = "generator", nullable = false, length = 20)
  private PublishGenerator generator;

  @Column(name = "credential_id", nullable = false, length = 26)
  private String credentialId;

  @Enumerated(EnumType.STRING)
  @Column(name = "mode", nullable = false, length = 20)
  private PublishMode mode;

  @Column(name = "enabled", nullable = false)
  private boolean enabled = true;

  protected ProjectPublishTarget() {}

  /**
   * Creates a target, enabled by default.
   *
   * @param id the ULID to use, or {@code null} to generate one
   */
  public ProjectPublishTarget(
      String id,
      String projectId,
      String specSourceId,
      PublishGenerator generator,
      String credentialId,
      PublishMode mode) {
    super(id);
    this.projectId = projectId;
    this.specSourceId = specSourceId;
    this.generator = generator;
    this.credentialId = credentialId;
    this.mode = mode;
  }

  public String getProjectId() {
    return projectId;
  }

  public String getSpecSourceId() {
    return specSourceId;
  }

  public PublishGenerator getGenerator() {
    return generator;
  }

  public String getCredentialId() {
    return credentialId;
  }

  public void setCredentialId(String credentialId) {
    this.credentialId = credentialId;
  }

  public PublishMode getMode() {
    return mode;
  }

  public void setMode(PublishMode mode) {
    this.mode = mode;
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }
}
