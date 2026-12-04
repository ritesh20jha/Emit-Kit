package dev.emitkit.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Spec sources, keyed by ULID. */
public interface SpecSourceRepository extends JpaRepository<SpecSource, String> {

  /** The source of a project with this slug, if it has one. */
  Optional<SpecSource> findByProjectIdAndSlug(String projectId, String slug);

  /**
   * A project's sources, oldest first. The default source was backfilled with the project's
   * creation time, so it sorts first.
   */
  List<SpecSource> findByProjectIdOrderByCreatedAtAscIdAsc(String projectId);

  /** The project's default source, which every project has. */
  default Optional<SpecSource> findDefault(String projectId) {
    return findByProjectIdAndSlug(projectId, SpecSource.DEFAULT_SLUG);
  }
}
