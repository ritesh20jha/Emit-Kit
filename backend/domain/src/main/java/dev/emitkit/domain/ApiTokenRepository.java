package dev.emitkit.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** API tokens, keyed by ULID. */
public interface ApiTokenRepository extends JpaRepository<ApiToken, String> {

  /** Every token with this lookup prefix, revoked or not. The caller compares hashes. */
  List<ApiToken> findByPrefix(String prefix);

  /** The active (not revoked) tokens of one org, newest first. */
  List<ApiToken> findByOrgIdAndRevokedAtIsNullOrderByCreatedAtDesc(String orgId);

  /**
   * Sets {@code last_used_at} to {@code now}, unless the token was used after {@code threshold}.
   * The threshold keeps the write to at most once a window per token. Returns the rows changed: 1,
   * or 0 when the write was skipped.
   */
  @Transactional
  @Modifying
  @Query(
      "update ApiToken t set t.lastUsedAt = :now where t.id = :id and (t.lastUsedAt is null or"
          + " t.lastUsedAt < :threshold)")
  int touchLastUsed(
      @Param("id") String id, @Param("now") Instant now, @Param("threshold") Instant threshold);
}
