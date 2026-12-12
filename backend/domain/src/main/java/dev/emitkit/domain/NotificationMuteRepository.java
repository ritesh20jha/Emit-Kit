package dev.emitkit.domain;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Per-user project email mutes, keyed by {@link NotificationMuteId}. */
public interface NotificationMuteRepository
    extends JpaRepository<NotificationMute, NotificationMuteId> {

  /** The user's mute of the project, if there is one. */
  Optional<NotificationMute> findByUserIdAndProjectId(String userId, String projectId);

  /** Whether the user has muted the project. */
  boolean existsByUserIdAndProjectId(String userId, String projectId);

  /** Removes the user's mute of the project, if there is one. Must run inside a transaction. */
  long deleteByUserIdAndProjectId(String userId, String projectId);
}
