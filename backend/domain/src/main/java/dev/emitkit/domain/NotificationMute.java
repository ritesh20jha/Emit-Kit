package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

/**
 * A user's email mute for one project. Maps to {@code notification_mutes}, which has no timestamps.
 * The composite key is {@code (userId, projectId)}, always set at construction. {@link #isNew()}
 * stays {@code true} until the row is persisted or loaded, so {@code save()} calls {@code
 * persist()} on the same instance rather than {@code merge()}.
 */
@Entity
@Table(name = "notification_mutes")
@IdClass(NotificationMuteId.class)
public class NotificationMute implements Persistable<NotificationMuteId> {

  @Id
  @Column(name = "user_id", nullable = false, length = 26)
  private String userId;

  @Id
  @Column(name = "project_id", nullable = false, length = 26)
  private String projectId;

  @Transient private boolean isNew = true;

  protected NotificationMute() {}

  public NotificationMute(String userId, String projectId) {
    this.userId = userId;
    this.projectId = projectId;
  }

  @PostPersist
  @PostLoad
  protected void markNotNew() {
    isNew = false;
  }

  /** Returns the composite key, built from the user and project ids. */
  @Override
  public NotificationMuteId getId() {
    return new NotificationMuteId(userId, projectId);
  }

  @Override
  public boolean isNew() {
    return isNew;
  }

  public String getUserId() {
    return userId;
  }

  public String getProjectId() {
    return projectId;
  }
}
