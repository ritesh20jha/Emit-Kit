package dev.emitkit.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Per-user project email mutes, keyed by {@link NotificationMuteId}. */
public interface NotificationMuteRepository
    extends JpaRepository<NotificationMute, NotificationMuteId> {

  /** The user's mute of the project, if there is one. */
  Optional<NotificationMute> findByUserIdAndProjectId(String userId, String projectId);

  /** Whether the user has muted the project. */
  boolean existsByUserIdAndProjectId(String userId, String projectId);

  /**
   * The lower-cased emails among {@code emails} that belong to a user who muted the project. A
   * user's email is matched case-insensitively. Callers pass lower-cased addresses and compare the
   * result the same way.
   */
  @Query(
      """
      select lower(u.email) from NotificationMute m, User u
      where u.id = m.userId and m.projectId = :projectId and lower(u.email) in :emails
      """)
  List<String> findMutedEmails(
      @Param("projectId") String projectId, @Param("emails") Collection<String> emails);

  /** Removes the user's mute of the project, if there is one. Must run inside a transaction. */
  long deleteByUserIdAndProjectId(String userId, String projectId);

  /**
   * Adds the user's mute of the project unless it is already there. Returns the rows added: 1, or 0
   * for a repeat. The conflict clause keeps two concurrent requests from failing on the key. Call
   * only inside a transaction.
   */
  @Modifying
  @Query(
      value =
          "INSERT INTO notification_mutes (user_id, project_id) VALUES (:userId, :projectId)"
              + " ON CONFLICT (user_id, project_id) DO NOTHING",
      nativeQuery = true)
  int insertIfAbsent(@Param("userId") String userId, @Param("projectId") String projectId);

  /**
   * Removes the user's mute of the project in one statement, so two concurrent removals do not
   * conflict on the row. Returns the rows removed: 1, or 0 when there was no mute. Call only inside
   * a transaction.
   */
  @Modifying
  @Query("DELETE FROM NotificationMute m WHERE m.userId = :userId AND m.projectId = :projectId")
  int deleteIfPresent(@Param("userId") String userId, @Param("projectId") String projectId);
}
