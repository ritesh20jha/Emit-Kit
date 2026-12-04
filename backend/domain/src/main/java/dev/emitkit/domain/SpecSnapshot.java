package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcType;
import org.hibernate.dialect.type.PostgreSQLJsonPGObjectJsonType;

/**
 * A stored copy of a project's OpenAPI spec, identified by its content hash. Maps to {@code
 * spec_snapshots}. {@code apiModel} is the parsed model as JSON text, which callers parse.
 */
@Entity
@Table(name = "spec_snapshots")
public class SpecSnapshot extends BaseEntity {

  @Column(name = "project_id", nullable = false, length = 26)
  private String projectId;

  /**
   * The spec source the snapshot's spec was read from. The V11 fill trigger sets it when an insert
   * leaves it null, so it is read back from the database rather than from the entity after {@code
   * persist}.
   */
  @Column(name = "spec_source_id", length = 26, updatable = false)
  private String specSourceId;

  @Column(name = "content_hash", nullable = false, length = 64)
  private String contentHash;

  @Column(name = "raw_content", nullable = false)
  private String rawContent;

  // A json column, bound as a json value. SqlTypes.JSON binds jsonb on PostgreSQL, which would
  // re-sort the keys of the model before storing it.
  @JdbcType(PostgreSQLJsonPGObjectJsonType.class)
  @Column(name = "api_model", nullable = false)
  private String apiModel;

  @Column(name = "info_version", nullable = false, length = 255)
  private String infoVersion;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  protected SpecSnapshot() {}

  /**
   * Creates a snapshot.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param apiModel the parsed model as JSON text
   */
  public SpecSnapshot(
      String id,
      String projectId,
      String contentHash,
      String rawContent,
      String apiModel,
      String infoVersion) {
    super(id);
    this.projectId = projectId;
    this.contentHash = contentHash;
    this.rawContent = rawContent;
    this.apiModel = apiModel;
    this.infoVersion = infoVersion;
  }

  /**
   * Replaces the columns that come from parsing the spec, with those of a fresh parse of the same
   * content. The content and its hash never change.
   *
   * @param apiModel the freshly parsed model as JSON text
   * @param infoVersion the freshly parsed info version
   */
  public void replaceParsedFields(String apiModel, String infoVersion) {
    this.apiModel = apiModel;
    this.infoVersion = infoVersion;
  }

  public String getProjectId() {
    return projectId;
  }

  public String getSpecSourceId() {
    return specSourceId;
  }

  public void setSpecSourceId(String specSourceId) {
    this.specSourceId = specSourceId;
  }

  public String getContentHash() {
    return contentHash;
  }

  public String getRawContent() {
    return rawContent;
  }

  public String getApiModel() {
    return apiModel;
  }

  public String getInfoVersion() {
    return infoVersion;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
