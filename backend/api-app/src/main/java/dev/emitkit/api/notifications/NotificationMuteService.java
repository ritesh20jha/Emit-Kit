package dev.emitkit.api.notifications;

import dev.emitkit.domain.NotificationMuteRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A user's email mutes of projects. Both writes are idempotent. */
@Service
public class NotificationMuteService {

  private final NotificationMuteRepository mutes;

  public NotificationMuteService(NotificationMuteRepository mutes) {
    this.mutes = mutes;
  }

  /** Mutes the project for the user. A second call changes nothing. */
  @Transactional
  public void mute(String userId, String projectId) {
    mutes.insertIfAbsent(userId, projectId);
  }

  /** Unmutes the project for the user. A call with no mute changes nothing. */
  @Transactional
  public void unmute(String userId, String projectId) {
    mutes.deleteByUserIdAndProjectId(userId, projectId);
  }
}
