package dev.emitkit.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Registry credentials, keyed by ULID. Every lookup from a request is scoped to an org. */
public interface PublishCredentialRepository extends JpaRepository<PublishCredential, String> {

  /** The org's credentials, by name. */
  List<PublishCredential> findByOrgIdOrderByNameAsc(String orgId);

  /** The credential with this id, only if it belongs to the org. */
  Optional<PublishCredential> findByIdAndOrgId(String id, String orgId);

  /** Whether the org already has a credential with this name. */
  boolean existsByOrgIdAndName(String orgId, String name);
}
