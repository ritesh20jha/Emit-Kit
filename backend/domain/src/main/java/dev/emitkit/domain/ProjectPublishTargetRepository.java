package dev.emitkit.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** Publish targets, keyed by ULID. */
public interface ProjectPublishTargetRepository
    extends JpaRepository<ProjectPublishTarget, String> {

  /** Whether any target uses this credential. Deleting a credential in use is a conflict. */
  boolean existsByCredentialId(String credentialId);

  List<ProjectPublishTarget> findByProjectId(String projectId);
}
