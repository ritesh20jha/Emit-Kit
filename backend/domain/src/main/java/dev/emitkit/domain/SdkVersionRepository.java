package dev.emitkit.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Released SDK versions, keyed by ULID. */
public interface SdkVersionRepository extends JpaRepository<SdkVersion, String> {

  /** A project's released versions, newest first. */
  List<SdkVersion> findByProjectIdOrderByCreatedAtDesc(String projectId);

  /** A project's newest released version, if it has released one. */
  Optional<SdkVersion> findFirstByProjectIdOrderByCreatedAtDescIdDesc(String projectId);

  /** Whether a project has already released this version. */
  boolean existsByProjectIdAndVersion(String projectId, String version);

  /** One spec source's released versions, newest first. */
  List<SdkVersion> findBySpecSourceIdOrderByCreatedAtDesc(String specSourceId);

  /** One spec source's newest released version, if it has released one. */
  Optional<SdkVersion> findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId);

  /** Whether one spec source has already released this version. */
  boolean existsBySpecSourceIdAndVersion(String specSourceId, String version);

  /** The version a run released, if it released one. */
  Optional<SdkVersion> findFirstByRunId(String runId);

  /** How many versions one spec source has released. */
  long countBySpecSourceId(String specSourceId);
}
