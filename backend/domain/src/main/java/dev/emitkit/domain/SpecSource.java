package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import org.hibernate.annotations.CreationTimestamp;
import org.springframework.lang.Nullable;

/**
 * One API spec of a project. Maps to {@code spec_sources}. Every project has a {@link #DEFAULT_SLUG
 * default} source, which v1 output paths and tags use. The slug is fixed at creation, because
 * output paths and tag names are built from it.
 */
@Entity
@Table(name = "spec_sources")
public class SpecSource extends BaseEntity {

  /** The slug of the source every project gets. It is reserved, and v1 output uses it. */
  public static final String DEFAULT_SLUG = "default";

  @Column(name = "project_id", nullable = false, updatable = false, length = 26)
  private String projectId;

  @Column(name = "name", nullable = false, length = 255)
  private String name;

  @Column(name = "slug", nullable = false, updatable = false, length = 40)
  private String slug;

  @Enumerated(EnumType.STRING)
  @Column(name = "kind", nullable = false, updatable = false, length = 16)
  private SpecSourceKind kind;

  @Column(name = "spec_path", length = 255)
  private String specPath;

  @Column(name = "url", length = 2048)
  private String url;

  @Column(name = "url_auth_header_enc")
  private String urlAuthHeaderEnc;

  @Column(name = "package_suffix", length = 30)
  private String packageSuffix;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  protected SpecSource() {}

  /**
   * Creates a spec source. The database checks that {@code specPath} and {@code url} match the
   * kind.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param slug a lowercase identifier, unique within the project
   * @param specPath the repository path, for {@link SpecSourceKind#REPO_FILE} only
   * @param url the document URL, for {@link SpecSourceKind#URL} only
   */
  public SpecSource(
      @Nullable String id,
      String projectId,
      String name,
      String slug,
      SpecSourceKind kind,
      @Nullable String specPath,
      @Nullable String url) {
    super(id);
    this.projectId = Objects.requireNonNull(projectId, "projectId");
    this.name = Objects.requireNonNull(name, "name");
    this.slug = Objects.requireNonNull(slug, "slug");
    this.kind = Objects.requireNonNull(kind, "kind");
    this.specPath = specPath;
    this.url = url;
  }

  public String getProjectId() {
    return projectId;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getSlug() {
    return slug;
  }

  public SpecSourceKind getKind() {
    return kind;
  }

  public String getSpecPath() {
    return specPath;
  }

  public void setSpecPath(String specPath) {
    this.specPath = specPath;
  }

  public String getUrl() {
    return url;
  }

  public void setUrl(String url) {
    this.url = url;
  }

  public String getUrlAuthHeaderEnc() {
    return urlAuthHeaderEnc;
  }

  /**
   * Sets the encrypted auth header. Callers encrypt the value with {@code SecretCipher} first.
   *
   * @param urlAuthHeaderEnc the ciphertext, never the plaintext header
   */
  public void setUrlAuthHeaderEnc(String urlAuthHeaderEnc) {
    this.urlAuthHeaderEnc = urlAuthHeaderEnc;
  }

  public String getPackageSuffix() {
    return packageSuffix;
  }

  public void setPackageSuffix(String packageSuffix) {
    this.packageSuffix = packageSuffix;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  /** Whether this is the project's default source. */
  public boolean isDefault() {
    return DEFAULT_SLUG.equals(slug);
  }

  /**
   * The prefix of the release tags for one product of this source. The default source keeps the v1
   * tag names; every other source puts its slug first.
   *
   * @param product the product name, such as {@code sdk} or {@code mcp}
   * @return {@code sdk/v} for the default source, {@code billing/sdk/v} for a source with slug
   *     {@code billing}
   */
  public String tagPrefix(String product) {
    return isDefault() ? product + "/v" : slug + "/" + product + "/v";
  }
}
