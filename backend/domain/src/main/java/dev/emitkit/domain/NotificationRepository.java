package dev.emitkit.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** In-app feed rows, keyed by ULID. Feed pages are keyset-ordered by created_at, then id. */
public interface NotificationRepository extends JpaRepository<Notification, String> {

  /**
   * Inserts a feed row unless the user already has one for this source event. Returns the rows
   * written: 1, or 0 for a redelivery. The conflict clause keeps the surrounding transaction usable
   * after a duplicate. Call only inside a transaction.
   */
  @Modifying
  @Query(
      value =
          "INSERT INTO notifications (id, user_id, org_id, event, source_event_id, title, body,"
              + " link, created_at)"
              + " VALUES (:id, :userId, :orgId, :event, :sourceEventId, :title, :body, :link,"
              + " :createdAt)"
              + " ON CONFLICT (source_event_id, user_id) DO NOTHING",
      nativeQuery = true)
  int insertIfAbsent(
      @Param("id") String id,
      @Param("userId") String userId,
      @Param("orgId") String orgId,
      @Param("event") String event,
      @Param("sourceEventId") String sourceEventId,
      @Param("title") String title,
      @Param("body") String body,
      @Param("link") String link,
      @Param("createdAt") Instant createdAt);

  /** The first page of a user's feed, newest first. */
  List<Notification> findByUserIdOrderByCreatedAtDescIdDesc(String userId, Pageable pageable);

  /** The page of a user's feed that follows the given cursor position, newest first. */
  @Query(
      "SELECT n FROM Notification n WHERE n.userId = :userId"
          + " AND (n.createdAt < :createdAt OR (n.createdAt = :createdAt AND n.id < :id))"
          + " ORDER BY n.createdAt DESC, n.id DESC")
  List<Notification> findAfter(
      @Param("userId") String userId,
      @Param("createdAt") Instant createdAt,
      @Param("id") String id,
      Pageable pageable);

  long countByUserIdAndReadAtIsNull(String userId);

  Optional<Notification> findFirstByUserIdOrderByCreatedAtDescIdDesc(String userId);

  /** Marks the unread rows among {@code ids} that belong to the user. Returns the rows changed. */
  @Modifying(clearAutomatically = true)
  @Query(
      "UPDATE Notification n SET n.readAt = :now"
          + " WHERE n.userId = :userId AND n.readAt IS NULL AND n.id IN :ids")
  int markRead(
      @Param("userId") String userId,
      @Param("ids") Collection<String> ids,
      @Param("now") Instant now);

  /** Marks every unread row of the user. Returns the rows changed. */
  @Modifying(clearAutomatically = true)
  @Query("UPDATE Notification n SET n.readAt = :now WHERE n.userId = :userId AND n.readAt IS NULL")
  int markAllRead(@Param("userId") String userId, @Param("now") Instant now);

  /** Deletes every row created before the cutoff. Returns the rows deleted. */
  @Modifying
  @Query("DELETE FROM Notification n WHERE n.createdAt < :cutoff")
  int deleteCreatedBefore(@Param("cutoff") Instant cutoff);
}
