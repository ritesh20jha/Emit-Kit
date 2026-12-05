package dev.emitkit.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Outbox rows, keyed by event id. The relay reads and marks them; retention deletes old ones. */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, String> {

  /**
   * Locks up to {@code limit} unpublished rows, oldest first, skipping rows another relay instance
   * has locked. Call only inside a transaction.
   */
  @Query(
      value =
          "SELECT * FROM outbox_events WHERE published_at IS NULL "
              + "ORDER BY created_at, id LIMIT :limit FOR UPDATE SKIP LOCKED",
      nativeQuery = true)
  List<OutboxEvent> lockUnpublished(@Param("limit") int limit);

  /**
   * Deletes published rows older than the cutoff and returns how many were removed. Call only
   * inside a transaction.
   */
  @Modifying
  @Query(value = "DELETE FROM outbox_events WHERE published_at < :cutoff", nativeQuery = true)
  int deletePublishedBefore(@Param("cutoff") Instant cutoff);
}
