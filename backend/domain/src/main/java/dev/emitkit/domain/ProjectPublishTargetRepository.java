package dev.emitkit.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Publish targets, keyed by ULID. */
public interface ProjectPublishTargetRepository
    extends JpaRepository<ProjectPublishTarget, String> {

  /** Whether any target uses this credential. Deleting a credential in use is a conflict. */
  boolean existsByCredentialId(String credentialId);

  List<ProjectPublishTarget> findByProjectId(String projectId);

  /** The enabled targets of one spec source, in any mode. */
  List<ProjectPublishTarget> findBySpecSourceIdAndEnabledTrue(String specSourceId);

  /**
   * The enabled targets of one spec source, in any mode, in id order. Each row is locked with
   * {@code FOR KEY SHARE} until the transaction ends. That lets the job inserts that follow pass
   * their foreign-key check, and it makes a replace that takes {@code FOR UPDATE} wait until those
   * inserts commit. Call inside a transaction, after the run lock, as {@link
   * #findByProjectIdForUpdate} requires.
   */
  @Query(
      value =
          "select * from project_publish_targets where spec_source_id = :specSourceId"
              + " and enabled = true order by id for key share",
      nativeQuery = true)
  List<ProjectPublishTarget> findEnabledBySpecSourceIdForKeyShare(
      @Param("specSourceId") String specSourceId);

  /**
   * The project's targets, each locked until the transaction ends, in id order. This is a native
   * {@code FOR UPDATE}: the JPA {@code PESSIMISTIC_WRITE} renders as {@code FOR NO KEY UPDATE} on
   * PostgreSQL, which does not conflict with the {@code FOR KEY SHARE} lock a foreign-key check
   * takes when a publish job is inserted. Only a full {@code FOR UPDATE} makes that insert wait.
   * Callers that lock the targets of several projects or insert jobs for several targets must use
   * the same id order, or two of them can deadlock.
   */
  @Query(
      value =
          "select * from project_publish_targets where project_id = :projectId order by id"
              + " for update",
      nativeQuery = true)
  List<ProjectPublishTarget> findByProjectIdForUpdate(@Param("projectId") String projectId);
}
