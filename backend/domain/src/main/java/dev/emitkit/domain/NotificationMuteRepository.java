package dev.emitkit.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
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
}
