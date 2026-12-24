package dev.emitkit.domain;

import jakarta.persistence.LockModeType;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Publish targets, keyed by ULID. */
public interface ProjectPublishTargetRepository
    extends JpaRepository<ProjectPublishTarget, String> {

  /** Whether any target uses this credential. Deleting a credential in use is a conflict. */
  boolean existsByCredentialId(String credentialId);

  List<ProjectPublishTarget> findByProjectId(String projectId);

  /**
   * The project's targets, each locked until the transaction ends. A publish job takes a key-share
   * lock on its target when it is inserted, so a replace that holds these locks cannot delete a
   * target out from under a job that is being inserted.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select t from ProjectPublishTarget t where t.projectId = :projectId")
  List<ProjectPublishTarget> findByProjectIdForUpdate(@Param("projectId") String projectId);
}
