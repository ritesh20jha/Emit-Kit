package dev.emitkit.domain;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Organization invites, keyed by ULID. */
public interface OrgInviteRepository extends JpaRepository<OrgInvite, String> {

  Optional<OrgInvite> findByTokenHash(String tokenHash);

  /** Pending (not yet accepted) invites for an org, newest first. */
  List<OrgInvite> findByOrgIdAndAcceptedAtIsNullOrderByCreatedAtDesc(String orgId);

  /** Pending invites for one email in one org. Used to replace an expired invite on re-invite. */
  List<OrgInvite> findByOrgIdAndEmailAndAcceptedAtIsNull(String orgId, String email);

  boolean existsByOrgIdAndEmailAndAcceptedAtIsNull(String orgId, String email);

  /**
   * Loads the invite with a row lock held until the transaction ends, so an accept and a cancel or
   * resend of the same invite cannot interleave.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select i from OrgInvite i where i.id = :id")
  Optional<OrgInvite> findByIdForUpdate(@Param("id") String id);
}
