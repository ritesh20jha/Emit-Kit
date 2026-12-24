package dev.emitkit.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Spec sources, keyed by ULID. */
public interface SpecSourceRepository extends JpaRepository<SpecSource, String> {

  /** The source of a project with this slug, if it has one. */
  Optional<SpecSource> findByProjectIdAndSlug(String projectId, String slug);

  /**
   * A project's sources, oldest first. The default source was backfilled with the project's
   * creation time, so it sorts first.
   */
  List<SpecSource> findByProjectIdOrderByCreatedAtAscIdAsc(String projectId);

  /**
   * Locks the given sources, in id order, until the transaction ends, and returns those that exist.
   * A source delete takes {@code FOR UPDATE} on its row, which conflicts with this lock, so a
   * writer that locks the sources before its targets waits for the delete instead of deadlocking
   * with it. The lock is {@code FOR KEY SHARE} and native because that is the exact mode needed: it
   * does not block the key-share locks that foreign-key inserts take on the same row. Callers pass
   * a non-empty list.
   */
  @Query(
      value = "select * from spec_sources where id in (:ids) order by id for key share",
      nativeQuery = true)
  List<SpecSource> findByIdInForKeyShare(@Param("ids") Collection<String> ids);

  /** The project's default source, which every project has. */
  default Optional<SpecSource> findDefault(String projectId) {
    return findByProjectIdAndSlug(projectId, SpecSource.DEFAULT_SLUG);
  }
}
