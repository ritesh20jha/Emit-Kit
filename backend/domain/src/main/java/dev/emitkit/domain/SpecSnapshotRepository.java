package dev.emitkit.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Spec snapshots, keyed by ULID. */
public interface SpecSnapshotRepository extends JpaRepository<SpecSnapshot, String> {

  /** The snapshot of a project with this content hash, if one was stored before. */
  Optional<SpecSnapshot> findByProjectIdAndContentHash(String projectId, String contentHash);

  List<SpecSnapshot> findByProjectIdOrderByCreatedAtDesc(String projectId);

  /** The snapshot of one spec source with this content hash, if one was stored before. */
  Optional<SpecSnapshot> findBySpecSourceIdAndContentHash(String specSourceId, String contentHash);

  /** The snapshots of one spec source, newest first. */
  List<SpecSnapshot> findBySpecSourceIdOrderByCreatedAtDesc(String specSourceId);

  /** The newest snapshot of one spec source; the id breaks ties in creation time. */
  Optional<SpecSnapshot> findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId);

  /**
   * The 100 newest snapshots of one spec source, newest first; the id breaks ties in creation time.
   */
  List<SpecSnapshotSummary> findTop100BySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId);

  /** The 100 newest snapshots of a project, newest first; the id breaks ties in creation time. */
  List<SpecSnapshotSummary> findTop100ByProjectIdOrderByCreatedAtDescIdDesc(String projectId);
}
