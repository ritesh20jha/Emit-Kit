package dev.emitkit.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** API tokens, keyed by ULID. */
public interface ApiTokenRepository extends JpaRepository<ApiToken, String> {

  /** Every token with this lookup prefix, revoked or not. The caller compares hashes. */
  List<ApiToken> findByPrefix(String prefix);

  /** The active (not revoked) tokens of one org, newest first. */
  List<ApiToken> findByOrgIdAndRevokedAtIsNullOrderByCreatedAtDesc(String orgId);
}
